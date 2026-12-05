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
)

data class BackgroundTaskInfo(
    val taskId: String,
    val command: String,
    val process: Process,
    val logBuffer: StringBuffer,
    val startedAtMs: Long,
    @Volatile var finished: Boolean = false,
    @Volatile var exitCode: Int? = null,
)

/**
 * Direct command execution engine for Openmi's autonomous AI agent.
 * Runs commands inside Openmi's embedded Termux shell with live streaming callbacks,
 * head+tail 16 KB output capping, timeout enforcement, and background task tracking.
 */
class OpenmiShellEngine(private val paths: OpenmiPaths) {

    private val backgroundTasks = ConcurrentHashMap<String, BackgroundTaskInfo>()

    @Volatile
    private var activeForegroundProcess: Process? = null

    fun cancelActiveCommand() {
        runCatching { activeForegroundProcess?.destroyForcibly() }
        activeForegroundProcess = null
    }

    suspend fun runCommand(
        command: String,
        cwd: File? = null,
        timeoutMs: Long = 120_000L,
        onOutputChunk: ((String) -> Unit)? = null,
    ): ShellCommandResult = withContext(Dispatchers.IO) {
        paths.ensureBaseDirs()
        val workDir = (cwd?.takeIf { it.isDirectory } ?: paths.projectsDir).apply { mkdirs() }
        val started = System.currentTimeMillis()
        val pb = buildShellProcessBuilder(command, workDir).apply {
            redirectErrorStream(true)
        }

        val proc = pb.start()
        activeForegroundProcess = proc

        val outputBuilder = StringBuilder()
        val readerThread = thread(start = true, isDaemon = true) {
            runCatching {
                BufferedReader(InputStreamReader(proc.inputStream)).use { reader ->
                    val buf = CharArray(2048)
                    var n: Int
                    while (reader.read(buf).also { n = it } != -1) {
                        val chunk = String(buf, 0, n)
                        synchronized(outputBuilder) {
                            if (outputBuilder.length < MAX_BUFFER_CHARS) {
                                outputBuilder.append(chunk)
                            }
                        }
                        onOutputChunk?.invoke(chunk)
                    }
                }
            }
        }

        val clampedTimeout = timeoutMs.coerceIn(2_000L, 600_000L)
        val exited = proc.waitFor(clampedTimeout, TimeUnit.MILLISECONDS)
        if (!exited) {
            runCatching { proc.destroyForcibly() }
        }
        readerThread.join(1500)
        if (activeForegroundProcess === proc) activeForegroundProcess = null

        val exitCode = if (exited) proc.exitValue() else 124
        val raw = synchronized(outputBuilder) { outputBuilder.toString() }
        val capped = capOutput(raw, MAX_OUTPUT_BYTES)
        ShellCommandResult(
            exitCode = exitCode,
            output = if (!exited) "$capped\n[Timed out after ${clampedTimeout}ms]" else capped,
            timedOut = !exited,
            durationMs = System.currentTimeMillis() - started,
        )
    }

    fun startBackgroundCommand(command: String, cwd: File? = null): String {
        paths.ensureBaseDirs()
        val workDir = (cwd?.takeIf { it.isDirectory } ?: paths.projectsDir).apply { mkdirs() }
        val pb = buildShellProcessBuilder(command, workDir).apply {
            redirectErrorStream(true)
        }
        val proc = pb.start()
        val taskId = "bg_${UUID.randomUUID().toString().take(8)}"
        val buffer = StringBuffer()
        val info = BackgroundTaskInfo(
            taskId = taskId,
            command = command,
            process = proc,
            logBuffer = buffer,
            startedAtMs = System.currentTimeMillis(),
        )
        backgroundTasks[taskId] = info

        thread(start = true, isDaemon = true) {
            runCatching {
                BufferedReader(InputStreamReader(proc.inputStream)).use { reader ->
                    val buf = CharArray(2048)
                    var n: Int
                    while (reader.read(buf).also { n = it } != -1) {
                        if (buffer.length < MAX_BUFFER_CHARS) {
                            buffer.append(buf, 0, n)
                        }
                    }
                }
                info.exitCode = proc.waitFor()
            }.onFailure {
                info.exitCode = -1
            }
            info.finished = true
        }
        return taskId
    }

    fun readBackgroundTask(taskId: String): String {
        val info = backgroundTasks[taskId] ?: return "Error: No background task found with id '$taskId'."
        val status = if (info.finished) "exited (code ${info.exitCode})" else "running"
        val elapsedSec = (System.currentTimeMillis() - info.startedAtMs) / 1000L
        val log = capOutput(info.logBuffer.toString(), MAX_OUTPUT_BYTES)
        return buildString {
            appendLine("task_id: $taskId")
            appendLine("status: $status (${elapsedSec}s)")
            appendLine("command: ${info.command}")
            appendLine("--- output ---")
            append(log.ifBlank { "(no output yet)" })
        }
    }

    private fun buildShellProcessBuilder(command: String, workDir: File): ProcessBuilder {
        return if (paths.isLinuxRootfsInstalled) {
            ProcessBuilder(paths.buildProotProcessCommand(listOf("-c", command), workDir)).apply {
                directory(workDir)
                environment().putAll(paths.buildProotEnvMap())
            }
        } else {
            ProcessBuilder(paths.commandShellPath, "-c", command).apply {
                directory(workDir)
                environment().putAll(paths.buildEnvironmentMap())
            }
        }
    }

    companion object {
        private const val MAX_BUFFER_CHARS = 128 * 1024
        const val MAX_OUTPUT_BYTES = 16 * 1024

        /** Keeps head + tail when output exceeds [maxChars], matching Openmi-cli's 16 KB cap. */
        fun capOutput(text: String, maxChars: Int = MAX_OUTPUT_BYTES): String {
            if (text.length <= maxChars) return text
            val headLen = (maxChars * 0.45).toInt()
            val tailLen = (maxChars * 0.45).toInt()
            val omitted = text.length - headLen - tailLen
            return text.take(headLen) +
                "\n\n... [$omitted characters truncated] ...\n\n" +
                text.takeLast(tailLen)
        }
    }
}
