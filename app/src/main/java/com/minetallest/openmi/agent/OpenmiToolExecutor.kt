package com.minetallest.openmi.agent

import com.minetallest.openmi.data.AppSettings
import com.minetallest.openmi.data.TodoItem
import com.minetallest.openmi.termux.OpenmiPaths
import com.minetallest.openmi.termux.OpenmiShellEngine
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.*
import okhttp3.OkHttpClient
import okhttp3.Request
import java.io.File
import java.util.concurrent.TimeUnit

data class ToolExecutionOutput(
    val resultText: String,
    val exitCode: Int? = null,
    val updatedTodos: List<TodoItem>? = null,
    val timedOut: Boolean = false,
    val subAgentRequests: Int = 0,
)

/**
 * Autonomous tool executor for Openmi's Android AI agent.
 * Implements all tools declared by the live Openmi-cli `/functions/v1/chat` Edge Function
 * (`run_command`, `read_task_output`, `read_file`, `write_file`, `edit_file`, `delete_file`,
 * `move_file`, `list_dir`, `grep`, `glob`, `todo_write`, `memory_write`, `web_fetch`, plus `spawn_agent` (read-only explore only, handled by MainViewModel).
 * Always auto-runs commands directly inside Openmi's embedded Termux environment.
 */
class OpenmiToolExecutor(
    private val paths: OpenmiPaths,
    private val shellEngine: OpenmiShellEngine,
    private val settingsProvider: () -> AppSettings = { AppSettings() },
) {
    private val http = OkHttpClient.Builder()
        .connectTimeout(15, TimeUnit.SECONDS)
        .readTimeout(20, TimeUnit.SECONDS)
        .followRedirects(true)
        .build()

    fun buildRuntimeSystemContext(workspaceDir: File): String {
        val isLinux = paths.isLinuxRootfsInstalled
        val distroId = paths.installedDistroId
        val distroLabel = when (distroId) {
            "alpine" -> "Alpine Linux 3.21 (apk add <pkg>)"
            "ubuntu" -> "Ubuntu 24.04 LTS (apt-get update && apt-get install -y <pkg>)"
            "termux" -> "Embedded Termux Linux"
            else -> if (isLinux) "On-Device Linux (PRoot)" else "Android sh (/system/bin/sh)"
        }
        val shellType = when {
            isLinux -> "$distroLabel via PRoot (${paths.guestShellPath})"
            paths.isLegacyTermuxInstalled -> "Termux bash (${paths.commandShellPath})"
            else -> "Android sh (/system/bin/sh)"
        }
        val memory = paths.memoryFile.takeIf { it.exists() }?.readText()?.trim().orEmpty()
        return buildString {
            appendLine("## Runtime Environment")
            appendLine("- Host: Openmi Android (native app with on-device Linux)")
            appendLine("- Package: com.minetallest.openmi")
            appendLine("- Linux Runtime: $shellType")
            if (isLinux) {
                appendLine("- Guest Workspace Path (inside run_command): ${paths.mapHostDirToGuest(workspaceDir)}")
                appendLine("- Host Workspace Root (for file tools): ${workspaceDir.absolutePath}")
                appendLine("- Package Manager: ${if (distroId == "ubuntu") "apt-get install -y <pkg> (run as fake root)" else "apk add <pkg> (run as fake root)"}")
            } else {
                appendLine("- Workspace Root: ${workspaceDir.absolutePath}")
                appendLine("- TMPDIR: ${paths.tmpDir.absolutePath}")
            }
            appendLine("- Permission Mode: always-auto-run (all shell commands execute immediately without prompts)")
            appendLine("- Command Timeout: You choose timeout_ms (2000-600000 ms, default 30000 ms) on run_command based on expected runtime; use run_in_background=true for servers or long watchers.")
            appendLine("- Notes: Use relative paths inside the workspace; install missing CLI tools via the Linux package manager when needed.")
            if (memory.isNotBlank()) {
                appendLine()
                appendLine("## Saved Project Memory")
                appendLine(memory.take(3000))
            }
        }
    }

    fun summarizeCall(toolName: String, args: JsonObject): Pair<String, String> {
        fun str(k: String) = args[k]?.jsonPrimitive?.contentOrNull.orEmpty()
        return when (toolName) {
            "run_command" -> "Run" to str("command")
            "read_task_output" -> "Task log" to str("task_id")
            "read_file" -> "Read" to str("path")
            "write_file" -> "Write" to str("path")
            "edit_file" -> "Edit" to str("path")
            "delete_file" -> "Delete" to str("path")
            "move_file" -> "Move" to "${str("from")} -> ${str("to")}"
            "list_dir" -> "List" to str("path").ifBlank { "." }
            "grep" -> "Search" to "${str("pattern")} in ${str("path").ifBlank { "." }}"
            "glob" -> "Find" to str("pattern")
            "todo_write" -> "Tasks" to "${args["todos"]?.jsonArray?.size ?: 0} items"
            "memory_write" -> "Memory" to str("mode").ifBlank { "append" }
            "web_fetch" -> "Fetch" to str("url")
            "spawn_agent" -> "Sub-agent" to "explore: " + str("prompt").take(60)
            else -> toolName to args.toString().take(120)
        }
    }

    suspend fun execute(
        toolName: String,
        args: JsonObject,
        workspaceDir: File,
        onLiveOutput: (String) -> Unit = {},
    ): ToolExecutionOutput = withContext(Dispatchers.IO) {
        workspaceDir.mkdirs()
        runCatching {
            when (toolName) {
                "run_command" -> execRunCommand(args, workspaceDir, onLiveOutput)
                "read_task_output" -> ToolExecutionOutput(shellEngine.readBackgroundTask(args.str("task_id")))
                "read_file" -> execReadFile(args, workspaceDir)
                "write_file" -> execWriteFile(args, workspaceDir)
                "edit_file" -> execEditFile(args, workspaceDir)
                "delete_file" -> execDeleteFile(args, workspaceDir)
                "move_file" -> execMoveFile(args, workspaceDir)
                "list_dir" -> execListDir(args, workspaceDir)
                "grep" -> execGrep(args, workspaceDir)
                "glob" -> execGlob(args, workspaceDir)
                "todo_write" -> execTodoWrite(args)
                "memory_write" -> execMemoryWrite(args)
                "web_fetch" -> execWebFetch(args)
                else -> ToolExecutionOutput("Tool '$toolName' is not supported in this build; use run_command instead.")
            }
        }.getOrElse { err ->
            ToolExecutionOutput("Error executing $toolName: ${err.message ?: err.javaClass.simpleName}", exitCode = 1)
        }
    }

    private suspend fun execRunCommand(
        args: JsonObject,
        workspaceDir: File,
        onLiveOutput: (String) -> Unit,
    ): ToolExecutionOutput {
        val command = args.str("command").trim()
        if (command.isBlank()) return ToolExecutionOutput("Error: command is required.", exitCode = 1)
        val requestedMs = args["timeout_ms"]?.jsonPrimitive?.longOrNull
        val effectiveTimeoutMs = OpenmiShellEngine.resolveCommandTimeoutMs(requestedMs)
        val inBg = args["run_in_background"]?.jsonPrimitive?.booleanOrNull == true
        if (inBg) {
            val bgMaxMs = maxOf(effectiveTimeoutMs, OpenmiShellEngine.DEFAULT_BG_TIMEOUT_MS)
                .coerceAtMost(OpenmiShellEngine.MAX_TIMEOUT_MS)
            val taskId = shellEngine.startBackgroundCommand(command, workspaceDir, bgMaxMs)
            val msg = "Started background command (timeout ${bgMaxMs / 1000}s).\ntask_id: $taskId\nUse read_task_output with task_id=\"$taskId\" to inspect logs."
            onLiveOutput(msg)
            return ToolExecutionOutput(msg, exitCode = 0)
        }
        val res = shellEngine.runCommand(command, workspaceDir, effectiveTimeoutMs, onLiveOutput)
        val out = buildString {
            appendLine("exit_code: ${res.exitCode}")
            if (res.timedOut) {
                appendLine("timed_out: true (limit ${effectiveTimeoutMs / 1000}s)")
            }
            if (res.output.isNotBlank()) append(res.output) else append("(no output)")
        }
        return ToolExecutionOutput(out, exitCode = res.exitCode, timedOut = res.timedOut)
    }

    private fun execReadFile(args: JsonObject, workspaceDir: File): ToolExecutionOutput {
        val file = resolvePath(workspaceDir, args.str("path"))
        if (!file.exists()) return ToolExecutionOutput("Error: File not found: ${file.path}", exitCode = 1)
        if (file.isDirectory) return ToolExecutionOutput("Error: Path is a directory: ${file.path}", exitCode = 1)
        val lines = file.readLines()
        val offset = (args["offset"]?.jsonPrimitive?.intOrNull ?: 1).coerceAtLeast(1)
        val limit = (args["limit"]?.jsonPrimitive?.intOrNull ?: 400).coerceIn(1, 1000)
        val slice = lines.drop(offset - 1).take(limit)
        val formatted = slice.mapIndexed { idx, line -> "${offset + idx}: $line" }.joinToString("\n")
        val rangeLabel = if (slice.isEmpty()) "0 lines of ${lines.size}" else "lines $offset..${offset + slice.size - 1} of ${lines.size}"
        val header = "File: ${file.name} ($rangeLabel)"
        return ToolExecutionOutput("$header\n${OpenmiShellEngine.capOutput(formatted)}", exitCode = 0)
    }

    private fun execWriteFile(args: JsonObject, workspaceDir: File): ToolExecutionOutput {
        val file = resolvePath(workspaceDir, args.str("path"))
        val content = args.str("content")
        file.parentFile?.mkdirs()
        file.writeText(content)
        return ToolExecutionOutput("Wrote ${content.length} chars to ${file.relativeToOrSelf(workspaceDir).path}", exitCode = 0)
    }

    private fun execEditFile(args: JsonObject, workspaceDir: File): ToolExecutionOutput {
        val file = resolvePath(workspaceDir, args.str("path"))
        if (!file.exists()) return ToolExecutionOutput("Error: File not found: ${file.path}", exitCode = 1)
        val oldStr = args.str("old_string")
        val newStr = args.str("new_string")
        val replaceAll = args["replace_all"]?.jsonPrimitive?.booleanOrNull == true
        val content = file.readText()
        if (oldStr.isEmpty()) return ToolExecutionOutput("Error: old_string cannot be empty.", exitCode = 1)
        val count = Regex.escape(oldStr).toRegex().findAll(content).count()
        if (count == 0) return ToolExecutionOutput("Error: old_string not found in ${file.name}.", exitCode = 1)
        if (!replaceAll && count > 1) {
            return ToolExecutionOutput("Error: old_string matched $count times; provide more context or set replace_all=true.", exitCode = 1)
        }
        val updated = if (replaceAll) content.replace(oldStr, newStr) else content.replaceFirst(oldStr, newStr)
        file.writeText(updated)
        return ToolExecutionOutput("Updated ${file.relativeToOrSelf(workspaceDir).path} ($count replacement${if (count == 1) "" else "s"}).", exitCode = 0)
    }

    private fun execDeleteFile(args: JsonObject, workspaceDir: File): ToolExecutionOutput {
        val file = resolvePath(workspaceDir, args.str("path"))
        if (!file.exists()) return ToolExecutionOutput("File already absent: ${file.path}", exitCode = 0)
        val ok = file.deleteRecursively()
        return ToolExecutionOutput(if (ok) "Deleted ${file.relativeToOrSelf(workspaceDir).path}" else "Failed to delete ${file.path}", exitCode = if (ok) 0 else 1)
    }

    private fun execMoveFile(args: JsonObject, workspaceDir: File): ToolExecutionOutput {
        val from = resolvePath(workspaceDir, args.str("from"))
        val to = resolvePath(workspaceDir, args.str("to"))
        if (!from.exists()) return ToolExecutionOutput("Error: Source not found: ${from.path}", exitCode = 1)
        to.parentFile?.mkdirs()
        val ok = from.renameTo(to)
        return ToolExecutionOutput(if (ok) "Moved ${from.name} -> ${to.relativeToOrSelf(workspaceDir).path}" else "Failed to move file", exitCode = if (ok) 0 else 1)
    }

    private fun execListDir(args: JsonObject, workspaceDir: File): ToolExecutionOutput {
        val dir = resolvePath(workspaceDir, args.str("path").ifBlank { "." })
        if (!dir.exists() || !dir.isDirectory) return ToolExecutionOutput("Error: Not a directory: ${dir.path}", exitCode = 1)
        val entries = dir.listFiles().orEmpty()
            .sortedWith(compareBy<File>({ !it.isDirectory }, { it.name.lowercase() }))
            .take(250)
            .joinToString("\n") { f ->
                if (f.isDirectory) "${f.name}/" else "${f.name} (${f.length()} B)"
            }
        return ToolExecutionOutput(entries.ifBlank { "(empty directory)" }, exitCode = 0)
    }

    private fun execGrep(args: JsonObject, workspaceDir: File): ToolExecutionOutput {
        val pattern = args.str("pattern")
        if (pattern.isBlank()) return ToolExecutionOutput("Error: pattern is required.", exitCode = 1)
        val root = resolvePath(workspaceDir, args.str("path").ifBlank { "." })
        if (!root.exists()) return ToolExecutionOutput("Error: Path not found: ${root.path}", exitCode = 1)

        val ignoreCase = args["ignore_case"]?.jsonPrimitive?.booleanOrNull
            ?: args["case_insensitive"]?.jsonPrimitive?.booleanOrNull
            ?: (args["case_sensitive"]?.jsonPrimitive?.booleanOrNull == false)
        val literalOnly = args["fixed_strings"]?.jsonPrimitive?.booleanOrNull == true ||
            args["literal"]?.jsonPrimitive?.booleanOrNull == true
        val maxResults = (args["max_results"]?.jsonPrimitive?.intOrNull ?: 60).coerceIn(1, 200)
        val contextLines = (args["context"]?.jsonPrimitive?.intOrNull
            ?: args["context_lines"]?.jsonPrimitive?.intOrNull
            ?: 0).coerceIn(0, 5)
        val include = args.str("include")
        val includeRegex = include.takeIf { it.isNotBlank() }?.let { globToRegex(it) }
        val matcher = compileGrepMatcher(pattern, ignoreCase = ignoreCase, literalOnly = literalOnly)
        val matches = mutableListOf<String>()

        val skipDirs = setOf(".git", "node_modules", "build", ".gradle", "dist", "target", "__pycache__")
        val files = if (root.isFile) sequenceOf(root) else root.walkTopDown()
            .onEnter { it.name !in skipDirs }
            .filter { it.isFile && it.length() < 2 * 1024 * 1024 && !isLikelyBinary(it) }

        for (file in files) {
            if (includeRegex != null && !includeRegex.matches(file.name)) continue
            val relPath = file.relativeToOrSelf(workspaceDir).path
            runCatching {
                if (contextLines == 0) {
                    file.useLines { seq ->
                        for ((idx, line) in seq.withIndex()) {
                            if (matches.size >= maxResults) break
                            if (matcher(line)) {
                                matches.add("$relPath:${idx + 1}: ${line.take(240)}")
                            }
                        }
                    }
                } else {
                    val allLines = file.readLines()
                    for ((idx, line) in allLines.withIndex()) {
                        if (matches.size >= maxResults) break
                        if (matcher(line)) {
                            val start = (idx - contextLines).coerceAtLeast(0)
                            val end = (idx + contextLines).coerceAtMost(allLines.lastIndex)
                            val block = (start..end).joinToString("\n") { i ->
                                val sep = if (i == idx) ":" else "-"
                                "$relPath$sep${i + 1}$sep ${allLines[i].take(240)}"
                            }
                            matches.add(block)
                        }
                    }
                }
            }
            if (matches.size >= maxResults) break
        }
        return ToolExecutionOutput(matches.joinToString("\n").ifBlank { "No matches found." }, exitCode = 0)
    }

    private fun isLikelyBinary(file: File): Boolean = runCatching {
        file.inputStream().use { input ->
            val buf = ByteArray(1024)
            val n = input.read(buf)
            if (n <= 0) return false
            for (i in 0 until n) {
                if (buf[i].toInt() == 0) return true
            }
            false
        }
    }.getOrDefault(false)

    private fun execGlob(args: JsonObject, workspaceDir: File): ToolExecutionOutput {
        val pattern = args.str("pattern").ifBlank { "*" }
        val root = resolvePath(workspaceDir, args.str("path").ifBlank { "." })
        val maxResults = (args["max_results"]?.jsonPrimitive?.intOrNull ?: 100).coerceIn(1, 300)
        val regex = globToRegex(pattern)
        val hits = root.walkTopDown()
            .onEnter { it.name != ".git" && it.name != "node_modules" && it.name != "build" }
            .filter { it.isFile }
            .map { it.relativeToOrSelf(root).path.replace('\\', '/') }
            .filter { regex.matches(it) || regex.matches(File(it).name) }
            .take(maxResults)
            .toList()
        return ToolExecutionOutput(hits.joinToString("\n").ifBlank { "No files matched '$pattern'." }, exitCode = 0)
    }

    private fun execTodoWrite(args: JsonObject): ToolExecutionOutput {
        val arr = args["todos"]?.jsonArray ?: JsonArray(emptyList())
        val items = arr.mapNotNull { elem ->
            val obj = elem as? JsonObject ?: return@mapNotNull null
            TodoItem(
                id = obj.str("id").ifBlank { "t_${System.nanoTime()}" },
                content = obj.str("content"),
                status = obj.str("status").ifBlank { "pending" },
            )
        }
        return ToolExecutionOutput("Updated checklist (${items.size} items).", exitCode = 0, updatedTodos = items)
    }

    private fun execMemoryWrite(args: JsonObject): ToolExecutionOutput {
        val content = args.str("content").trim()
        val mode = args.str("mode").ifBlank { "append" }
        paths.memoryFile.parentFile?.mkdirs()
        if (mode == "replace") {
            paths.memoryFile.writeText("$content\n")
        } else {
            paths.memoryFile.appendText("\n$content\n")
        }
        return ToolExecutionOutput("Saved note to project memory ($mode).", exitCode = 0)
    }

    private fun execWebFetch(args: JsonObject): ToolExecutionOutput {
        val url = args.str("url").trim()
        if (!url.startsWith("http://") && !url.startsWith("https://")) {
            return ToolExecutionOutput("Error: Only http:// and https:// URLs are allowed.", exitCode = 1)
        }
        val maxChars = (args["max_chars"]?.jsonPrimitive?.intOrNull ?: 16384).coerceIn(500, 16384)
        val req = Request.Builder().url(url).header("User-Agent", "Openmi-Android/1.0").get().build()
        http.newCall(req).execute().use { resp ->
            val raw = resp.body.string()
            val stripped = raw
                .replace(Regex("(?is)<script[^>]*>.*?</script>"), "")
                .replace(Regex("(?is)<style[^>]*>.*?</style>"), "")
                .replace(Regex("<[^>]+>"), " ")
                .replace(Regex("[ \\t\\r]+"), " ")
                .replace(Regex("\\n{3,}"), "\n\n")
                .trim()
            return ToolExecutionOutput("HTTP ${resp.code}\n${stripped.take(maxChars)}", exitCode = if (resp.isSuccessful) 0 else 1)
        }
    }

    private fun resolvePath(workspaceDir: File, rawPath: String): File {
        val trimmed = rawPath.trim()
        if (trimmed.isEmpty() || trimmed == ".") return workspaceDir
        val homeBase = if (paths.isLinuxRootfsInstalled) File(paths.rootfsDir, "root") else paths.homeDir
        val expanded = when {
            trimmed == "~" -> homeBase
            trimmed.startsWith("~/") -> File(homeBase, trimmed.removePrefix("~/"))
            trimmed.startsWith("/") -> paths.mapGuestPathToHost(trimmed, workspaceDir) ?: File(trimmed)
            else -> File(workspaceDir, trimmed)
        }
        return expanded.canonicalFile
    }

    private fun JsonObject.str(key: String): String = this[key]?.jsonPrimitive?.contentOrNull.orEmpty()

    companion object {
        fun compileGrepMatcher(
            pattern: String,
            ignoreCase: Boolean = false,
            literalOnly: Boolean = false,
        ): (String) -> Boolean {
            if (literalOnly) {
                return { line -> line.contains(pattern, ignoreCase = ignoreCase) }
            }
            val regex = runCatching {
                val opts = if (ignoreCase) setOf(RegexOption.IGNORE_CASE) else emptySet()
                Regex(pattern, opts)
            }.getOrNull()
            return if (regex != null) {
                { line -> regex.containsMatchIn(line) }
            } else {
                { line -> line.contains(pattern, ignoreCase = ignoreCase) }
            }
        }

        fun globToRegex(glob: String): Regex {
            val sb = StringBuilder("^")
            var i = 0
            while (i < glob.length) {
                when (val c = glob[i]) {
                    '*' -> {
                        if (i + 1 < glob.length && glob[i + 1] == '*') {
                            sb.append(".*")
                            i++
                        } else {
                            sb.append("[^/]*")
                        }
                    }
                    '?' -> sb.append("[^/]")
                    '.', '+', '(', ')', '|', '^', '$', '{', '}', '[', ']', '\\' -> sb.append('\\').append(c)
                    else -> sb.append(c)
                }
                i++
            }
            sb.append('$')
            return Regex(sb.toString())
        }
    }
}
