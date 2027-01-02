package com.minetallest.openmi.termux

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.BufferedReader
import java.io.File
import java.io.InputStreamReader
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.TimeUnit
import kotlin.concurrent.thread

data class ShellCommandResult(
    val exitCode: Int,
    val output: String,
    val timedOut: Boolean = false,
    val durationMs: Long = 0L,
    val autoBackgrounded: Boolean = false,
    val taskId: String? = null,
)

/**
 * Rolling head+tail output buffer that preserves the first [headLimit] chars and
 * continuously rolls the last [tailLimit] chars so long build/test logs NEVER lose their tail.
 */
class RollingShellBuffer(
    private val headLimit: Int = 16 * 1024,
    private val tailLimit: Int = 240 * 1024,
) {
    private val head = StringBuilder()
    private val tail = StringBuilder()
    private var totalChars = 0
    private var droppedMiddleChars = 0

    @Synchronized
    fun append(chunk: String) {
        if (chunk.isEmpty()) return
        totalChars += chunk.length
        var rem = chunk
        if (head.length < headLimit) {
            val need = headLimit - head.length
            if (rem.length <= need) {
                head.append(rem)
                return
            }
            head.append(rem, 0, need)
            rem = rem.substring(need)
        }
        tail.append(rem)
        if (tail.length > tailLimit) {
            val excess = tail.length - tailLimit
            tail.delete(0, excess)
            droppedMiddleChars += excess
        }
    }

    @Synchronized
    fun length(): Int = totalChars

    @Synchronized
    override fun toString(): String {
        if (droppedMiddleChars <= 0) return head.toString() + tail.toString()
        return head.toString() +
            "\n\n... [$droppedMiddleChars middle characters omitted; showing head and live tail] ...\n\n" +
            tail.toString()
    }
}

data class PersistedShellContext(
    @Volatile var cwd: File,
    val env: ConcurrentHashMap<String, String> = ConcurrentHashMap(),
)

data class BackgroundTaskInfo(
    val taskId: String,
    val command: String,
    val process: Process,
    val logBuffer: RollingShellBuffer,
    val startedAtMs: Long,
    val maxDurationMs: Long = OpenmiShellEngine.DEFAULT_BG_TIMEOUT_MS,
    val autoBackgrounded: Boolean = false,
    @Volatile var finished: Boolean = false,
    @Volatile var finishedAtMs: Long = 0L,
    @Volatile var timedOut: Boolean = false,
    @Volatile var exitCode: Int? = null,
)

/**
 * Direct command execution engine for Openmi's autonomous AI agent on Android.
 *
 * Features:
 * - Persists working directory (`cd`) and exported env vars across `run_command` calls per workspace/session.
 * - Uses [RollingShellBuffer] (head + live rolling tail) + 48 KB output cap so real error tails are never lost.
 * - Auto-backgrounds commands that exceed their foreground timeout instead of killing them.
 * - Supports per-owner cancellation, `stop_task`, `list_tasks`, and incremental `read_task_output`.
 */
class OpenmiShellEngine(private val paths: OpenmiPaths) {

    private data class TrackedForegroundProcess(val ownerKey: String, val process: Process)

    private val backgroundTasks = ConcurrentHashMap<String, BackgroundTaskInfo>()
    private val activeForegroundProcesses = ConcurrentHashMap<String, TrackedForegroundProcess>()
    private val shellContexts = ConcurrentHashMap<String, PersistedShellContext>()

    fun getPersistedCwd(sessionKey: String, fallbackDir: File): File {
        val ctx = shellContexts[sessionKey]
        return if (ctx != null && ctx.cwd.isDirectory) ctx.cwd else fallbackDir
    }

    fun resetShellContext(sessionKey: String) {
        shellContexts.remove(sessionKey)
    }

    fun cancelActiveCommand(includeBackgroundTasks: Boolean = false) {
        val snapshot = activeForegroundProcesses.values.toList()
        activeForegroundProcesses.clear()
        for (entry in snapshot) {
            terminateProcess(entry.process)
        }
        if (includeBackgroundTasks) {
            for (task in backgroundTasks.values) {
                if (!task.finished) {
                    terminateProcess(task.process)
                    task.finished = true
                    task.finishedAtMs = System.currentTimeMillis()
                    task.exitCode = -1
                }
            }
        }
    }

    fun cancelCommandsForOwner(ownerKey: String) {
        val matchingKeys = activeForegroundProcesses.entries
            .filter { it.value.ownerKey == ownerKey }
            .map { it.key }
        for (k in matchingKeys) {
            activeForegroundProcesses.remove(k)?.let { terminateProcess(it.process) }
        }
    }

    val activeForegroundCount: Int
        get() = activeForegroundProcesses.size

    suspend fun runCommand(
        command: String,
        cwd: File? = null,
        timeoutMs: Long = DEFAULT_COMMAND_TIMEOUT_MS,
        onOutputChunk: ((String) -> Unit)? = null,
        sessionKey: String? = null,
        ownerKey: String = "coordinator",
        autoBackgroundOnTimeout: Boolean = false,
    ): ShellCommandResult = withContext(Dispatchers.IO) {
        paths.ensureBaseDirs()
        val baseDir = (cwd?.takeIf { it.isDirectory } ?: paths.projectsDir).apply { mkdirs() }
        val ctxKey = sessionKey ?: baseDir.absolutePath
        val shellCtx = shellContexts.computeIfAbsent(ctxKey) { PersistedShellContext(baseDir) }
        val workDir = if (shellCtx.cwd.isDirectory) shellCtx.cwd else baseDir
        val started = System.currentTimeMillis()
        val mode = paths.activeShellMode

        val stateFile = File(paths.tmpDir.apply { mkdirs() }, "openmi_sh_${UUID.randomUUID().toString().take(8)}.state")
        val wrappedCommand = buildStateCapturingCommand(command, stateFile)
        val pb = buildShellProcessBuilder(wrappedCommand, workDir, shellCtx.env).apply {
            redirectErrorStream(true)
        }

        val runId = UUID.randomUUID().toString()
        val proc = pb.start()
        activeForegroundProcesses[runId] = TrackedForegroundProcess(ownerKey, proc)
        runCatching { proc.outputStream.close() }

        val outputBuffer = RollingShellBuffer()
        val readerThread = thread(start = true, isDaemon = true) {
            runCatching {
                BufferedReader(InputStreamReader(proc.inputStream)).use { reader ->
                    val buf = CharArray(2048)
                    var n: Int
                    while (reader.read(buf).also { n = it } != -1) {
                        val chunk = String(buf, 0, n)
                        outputBuffer.append(chunk)
                        onOutputChunk?.invoke(chunk)
                    }
                }
            }
        }

        val clampedTimeout = timeoutMs.coerceIn(MIN_TIMEOUT_MS, MAX_TIMEOUT_MS)
        val exited = proc.waitFor(clampedTimeout, TimeUnit.MILLISECONDS)
        activeForegroundProcesses.remove(runId)

        if (!exited && autoBackgroundOnTimeout) {
            // Move running process into background task registry instead of killing it
            runCatching { stateFile.delete() }
            pruneFinishedBackgroundTasks()
            val taskId = "bg_${UUID.randomUUID().toString().take(8)}"
            val bgMaxMs = maxOf(DEFAULT_BG_TIMEOUT_MS, clampedTimeout * 4L)
            val info = BackgroundTaskInfo(
                taskId = taskId,
                command = command,
                process = proc,
                logBuffer = outputBuffer,
                startedAtMs = started,
                maxDurationMs = bgMaxMs,
                autoBackgrounded = true,
            )
            backgroundTasks[taskId] = info
            thread(start = true, isDaemon = true) {
                runCatching {
                    val bgDone = proc.waitFor(bgMaxMs, TimeUnit.MILLISECONDS)
                    if (!bgDone) {
                        info.timedOut = true
                        terminateProcess(proc)
                        outputBuffer.append("\n[Background task timed out after ${bgMaxMs / 1000}s]")
                        info.exitCode = EXIT_CODE_TIMEOUT
                    } else {
                        info.exitCode = proc.exitValue()
                    }
                    readerThread.join(1000)
                }.onFailure {
                    info.exitCode = -1
                }
                info.finishedAtMs = System.currentTimeMillis()
                info.finished = true
            }
            val partial = capOutput(outputBuffer.toString(), 16 * 1024)
            val note = "[Command exceeded ${clampedTimeout / 1000}s and was moved to background task '$taskId'. Use read_task_output or stop_task with task_id=\"$taskId\".]"
            onOutputChunk?.invoke("\n$note")
            return@withContext ShellCommandResult(
                exitCode = 0,
                output = if (partial.isBlank()) note else "$partial\n\n$note",
                timedOut = false,
                durationMs = System.currentTimeMillis() - started,
                autoBackgrounded = true,
                taskId = taskId,
            )
        }

        if (!exited) {
            terminateProcess(proc)
            onOutputChunk?.invoke("\n[Command timed out after ${clampedTimeout / 1000}s]")
        }
        readerThread.join(1500)

        val exitCode = if (exited) proc.exitValue() else EXIT_CODE_TIMEOUT
        if (exited) {
            applyPersistedShellState(stateFile, shellCtx, pb.environment())
        } else {
            runCatching { stateFile.delete() }
        }

        if (exited && exitCode == 0 && mode == ShellMode.NATIVE_TERMUX && isPackageInstallCommand(command)) {
            runCatching {
                TermuxPathPatcher.patchPrefix(
                    prefixDir = paths.prefixDir,
                    targetAppId = paths.termuxPrefixAppId,
                    force = true,
                    onlyModifiedSinceMs = (started - 2_000L).coerceAtLeast(1L),
                )
            }
        }
        val raw = outputBuffer.toString()
        val capped = capOutput(raw, MAX_OUTPUT_BYTES)
        val timeoutNotice = "[Command timed out after ${clampedTimeout / 1000}s]"
        ShellCommandResult(
            exitCode = exitCode,
            output = if (!exited) {
                if (capped.isBlank()) timeoutNotice else "$capped\n$timeoutNotice"
            } else {
                capped
            },
            timedOut = !exited,
            durationMs = System.currentTimeMillis() - started,
        )
    }

    fun startBackgroundCommand(
        command: String,
        cwd: File? = null,
        maxDurationMs: Long = DEFAULT_BG_TIMEOUT_MS,
        sessionKey: String? = null,
    ): String {
        pruneFinishedBackgroundTasks()
        paths.ensureBaseDirs()
        val baseDir = (cwd?.takeIf { it.isDirectory } ?: paths.projectsDir).apply { mkdirs() }
        val shellCtx = shellContexts[sessionKey ?: baseDir.absolutePath]
        val workDir = if (shellCtx != null && shellCtx.cwd.isDirectory) shellCtx.cwd else baseDir
        val pb = buildShellProcessBuilder(command, workDir, shellCtx?.env ?: emptyMap()).apply {
            redirectErrorStream(true)
        }
        val proc = pb.start()
        runCatching { proc.outputStream.close() }
        val taskId = "bg_${UUID.randomUUID().toString().take(8)}"
        val buffer = RollingShellBuffer()
        val clampedMaxMs = maxDurationMs.coerceIn(MIN_TIMEOUT_MS, MAX_BG_TIMEOUT_MS)
        val info = BackgroundTaskInfo(
            taskId = taskId,
            command = command,
            process = proc,
            logBuffer = buffer,
            startedAtMs = System.currentTimeMillis(),
            maxDurationMs = clampedMaxMs,
        )
        backgroundTasks[taskId] = info

        val readerThread = thread(start = true, isDaemon = true) {
            runCatching {
                BufferedReader(InputStreamReader(proc.inputStream)).use { reader ->
                    val buf = CharArray(2048)
                    var n: Int
                    while (reader.read(buf).also { n = it } != -1) {
                        buffer.append(String(buf, 0, n))
                    }
                }
            }
        }

        thread(start = true, isDaemon = true) {
            runCatching {
                val exited = proc.waitFor(clampedMaxMs, TimeUnit.MILLISECONDS)
                if (!exited) {
                    info.timedOut = true
                    terminateProcess(proc)
                    buffer.append("\n[Background task timed out after ${clampedMaxMs / 1000}s]")
                    info.exitCode = EXIT_CODE_TIMEOUT
                } else {
                    info.exitCode = proc.exitValue()
                }
                readerThread.join(1000)
            }.onFailure {
                info.exitCode = -1
            }
            info.finishedAtMs = System.currentTimeMillis()
            info.finished = true
        }
        return taskId
    }

    fun stopBackgroundTask(taskId: String): String {
        val info = backgroundTasks[taskId] ?: return "Error: No background task found with id '$taskId'."
        if (!info.finished) {
            terminateProcess(info.process)
            info.finished = true
            info.finishedAtMs = System.currentTimeMillis()
            info.exitCode = -1
        }
        return "Stopped background task '$taskId'."
    }

    fun listBackgroundTasks(): String {
        pruneFinishedBackgroundTasks()
        if (backgroundTasks.isEmpty()) return "No background tasks."
        val now = System.currentTimeMillis()
        return backgroundTasks.values
            .sortedByDescending { it.startedAtMs }
            .joinToString("\n") { t ->
                val elapsed = ((if (t.finished && t.finishedAtMs > 0) t.finishedAtMs else now) - t.startedAtMs) / 1000L
                val status = if (t.finished) "exited (${t.exitCode})" else "running"
                "- ${t.taskId} [$status, ${elapsed}s, ${t.logBuffer.length()} chars]: ${t.command.take(100)}"
            }
    }

    private fun pruneFinishedBackgroundTasks() {
        val now = System.currentTimeMillis()
        val finished = backgroundTasks.values.filter { it.finished }
        finished.filter { it.finishedAtMs > 0L && now - it.finishedAtMs > FINISHED_TASK_TTL_MS }
            .forEach { backgroundTasks.remove(it.taskId) }
        val remainingFinished = backgroundTasks.values.filter { it.finished }
        if (remainingFinished.size > MAX_FINISHED_TASKS) {
            remainingFinished
                .sortedBy { it.finishedAtMs }
                .take(remainingFinished.size - MAX_FINISHED_TASKS)
                .forEach { backgroundTasks.remove(it.taskId) }
        }
    }

    fun readBackgroundTask(taskId: String, offset: Int? = null, tailLines: Int? = null): String {
        val info = backgroundTasks[taskId] ?: return "Error: No background task found with id '$taskId'."
        val status = when {
            info.timedOut -> "timed out after ${info.maxDurationMs / 1000}s (code ${info.exitCode ?: EXIT_CODE_TIMEOUT})"
            info.finished -> "exited (code ${info.exitCode})"
            else -> "running (timeout ${info.maxDurationMs / 1000}s)"
        }
        val elapsedSec = (System.currentTimeMillis() - info.startedAtMs) / 1000L
        val full = info.logBuffer.toString()
        val body = when {
            offset != null && offset >= 0 -> capOutput(full.drop(offset.coerceAtMost(full.length)), MAX_OUTPUT_BYTES)
            tailLines != null && tailLines > 0 -> capOutput(full.lines().takeLast(tailLines).joinToString("\n"), MAX_OUTPUT_BYTES)
            else -> capOutput(full, MAX_OUTPUT_BYTES)
        }
        return buildString {
            appendLine("task_id: $taskId")
            appendLine("status: $status (${elapsedSec}s)")
            appendLine("next_offset: ${full.length}")
            appendLine("command: ${info.command}")
            appendLine("--- output ---")
            append(body.ifBlank { "(no output yet)" })
        }
    }

    private fun buildStateCapturingCommand(command: String, stateFile: File): String {
        val quoted = "'${stateFile.absolutePath.replace("'", "'\\''")}'"
        return buildString {
            appendLine("__openmi_save_state() {")
            appendLine("  __openmi_ec=\$?")
            appendLine("  { printf 'CWD=%s\\n' \"\$PWD\"; env 2>/dev/null | sed 's/^/ENV=/'; } > $quoted 2>/dev/null || true")
            appendLine("  exit \$__openmi_ec")
            appendLine("}")
            appendLine("trap __openmi_save_state EXIT")
            append(command)
        }
    }

    private fun applyPersistedShellState(
        stateFile: File,
        ctx: PersistedShellContext,
        baseEnv: Map<String, String>,
    ) {
        if (!stateFile.isFile) return
        runCatching {
            for (line in stateFile.readLines()) {
                when {
                    line.startsWith("CWD=") -> {
                        val nextDir = File(line.removePrefix("CWD=").trim())
                        if (nextDir.isDirectory) ctx.cwd = nextDir
                    }
                    line.startsWith("ENV=") -> {
                        val kv = line.removePrefix("ENV=")
                        val eq = kv.indexOf('=')
                        if (eq > 0) {
                            val k = kv.substring(0, eq)
                            val v = kv.substring(eq + 1)
                            if (k !in SKIP_PERSIST_ENV_KEYS && baseEnv[k] != v) {
                                ctx.env[k] = v
                            }
                        }
                    }
                }
            }
        }
        runCatching { stateFile.delete() }
    }

    private fun terminateProcess(proc: Process) {
        val pid = extractProcessPid(proc)
        if (pid != null && pid > 0) {
            runCatching { android.os.Process.sendSignal(-pid, 15) }
            runCatching { android.os.Process.sendSignal(pid, 15) }
            runCatching {
                ProcessBuilder("/system/bin/sh", "-c", "pkill -TERM -P $pid 2>/dev/null; kill -TERM -$pid 2>/dev/null || true")
                    .start()
                    .waitFor(200, TimeUnit.MILLISECONDS)
            }
        }
        runCatching { proc.destroy() }
        val stopped = runCatching { proc.waitFor(150, TimeUnit.MILLISECONDS) }.getOrDefault(false)
        if (!stopped && pid != null && pid > 0) {
            runCatching { android.os.Process.sendSignal(-pid, 9) }
            runCatching { android.os.Process.sendSignal(pid, 9) }
            runCatching {
                ProcessBuilder("/system/bin/sh", "-c", "pkill -KILL -P $pid 2>/dev/null; kill -KILL -$pid 2>/dev/null || true")
                    .start()
                    .waitFor(200, TimeUnit.MILLISECONDS)
            }
        }
        runCatching { proc.destroyForcibly() }
        runCatching { proc.outputStream.close() }
        runCatching { proc.inputStream.close() }
        runCatching { proc.errorStream.close() }
    }

    private fun extractProcessPid(proc: Process): Int? = runCatching {
        val pidField = proc.javaClass.getDeclaredField("pid").apply { isAccessible = true }
        (pidField.get(proc) as? Number)?.toInt()
    }.getOrNull()

    private fun buildShellProcessBuilder(
        command: String,
        workDir: File,
        extraEnv: Map<String, String> = emptyMap(),
    ): ProcessBuilder {
        return when (paths.activeShellMode) {
            ShellMode.NATIVE_TERMUX -> ProcessBuilder(paths.nativeTermuxShellPath, "-c", command).apply {
                directory(workDir)
                val env = environment()
                env.clear()
                env.putAll(paths.buildNativeTermuxEnvMap())
                env.putAll(extraEnv)
            }
            ShellMode.ANDROID_SH -> ProcessBuilder("/system/bin/sh", "-c", command).apply {
                directory(workDir)
                val env = environment()
                env.putAll(paths.buildEnvironmentMap())
                env.putAll(extraEnv)
            }
        }
    }

    companion object {
        private val SKIP_PERSIST_ENV_KEYS = setOf("_", "PWD", "OLDPWD", "SHLVL", "RANDOM", "SECONDS", "LINENO")
        private const val FINISHED_TASK_TTL_MS = 60 * 60_000L
        private const val MAX_FINISHED_TASKS = 128
        const val MAX_OUTPUT_BYTES = 48 * 1024
        const val MIN_TIMEOUT_MS = 2_000L
        const val MAX_TIMEOUT_MS = 600_000L
        const val MAX_BG_TIMEOUT_MS = 3_600_000L
        const val DEFAULT_COMMAND_TIMEOUT_MS = 60_000L
        const val DEFAULT_BG_TIMEOUT_MS = 1_800_000L
        const val EXIT_CODE_TIMEOUT = 124

        private val PKG_INSTALL_REGEX = Regex(
            """(?i)(^|[;&|]\s*)(pkg|apt|apt-get|dpkg)\s+(install|upgrade|dist-upgrade|full-upgrade|reinstall|i|-i)\b""",
        )

        fun isPackageInstallCommand(command: String): Boolean = PKG_INSTALL_REGEX.containsMatchIn(command)

        fun resolveCommandTimeoutMs(
            requestedMs: Long?,
            defaultMs: Long = DEFAULT_COMMAND_TIMEOUT_MS,
        ): Long {
            val base = if (requestedMs != null && requestedMs > 0L) requestedMs else defaultMs
            return base.coerceIn(MIN_TIMEOUT_MS, MAX_TIMEOUT_MS)
        }

        /** Keeps head (35%) + true tail (60%) when output exceeds [maxChars]. */
        fun capOutput(text: String, maxChars: Int = MAX_OUTPUT_BYTES): String {
            if (text.length <= maxChars) return text
            val headLen = (maxChars * 0.35).toInt()
            val tailLen = (maxChars * 0.60).toInt()
            val omitted = text.length - headLen - tailLen
            return text.take(headLen) +
                "\n\n... [$omitted characters truncated] ...\n\n" +
                text.takeLast(tailLen)
        }
    }
}
