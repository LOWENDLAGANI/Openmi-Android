package com.minetallest.openmi.termux

import android.content.Context
import android.system.Os
import com.minetallest.openmi.BuildConfig
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import okhttp3.Request
import java.io.BufferedReader
import java.io.File
import java.io.FileOutputStream
import java.io.InputStream
import java.io.InputStreamReader
import java.util.concurrent.TimeUnit
import java.util.zip.ZipInputStream

sealed interface BootstrapState {
    data object Checking : BootstrapState
    data object NotInstalled : BootstrapState
    data class Downloading(val progress: Float, val message: String) : BootstrapState
    data class Extracting(val progress: Float, val message: String) : BootstrapState
    data object Ready : BootstrapState
    data object FallbackShell : BootstrapState
    data class Error(val message: String) : BootstrapState
}

/**
 * Installs and manages Openmi's custom `com.minetallest.openmi` Termux Linux bootstrap.
 *
 * Installation priority:
 * 1. Already installed at `$PREFIX/bin/bash` (or `sh`).
 * 2. Bundled APK asset `assets/bootstrap-<arch>.zip` (included when built by CI with custom bootstrap).
 * 3. On-demand download from GitHub Releases (`BuildConfig.BOOTSTRAP_REPO` / `BuildConfig.BOOTSTRAP_TAG`).
 * 4. Optional fallback to Android `/system/bin/sh` so users can still run basic shell commands offline.
 */
class OpenmiBootstrapManager(
    private val context: Context,
    val paths: OpenmiPaths,
) {
    private val http = OkHttpClient.Builder()
        .connectTimeout(20, TimeUnit.SECONDS)
        .readTimeout(120, TimeUnit.SECONDS)
        .followRedirects(true)
        .build()

    private val _state = MutableStateFlow<BootstrapState>(BootstrapState.Checking)
    val state: StateFlow<BootstrapState> = _state.asStateFlow()

    fun checkStatus(): BootstrapState {
        paths.ensureBaseDirs()
        val next = if (paths.isBootstrapInstalled) BootstrapState.Ready else BootstrapState.NotInstalled
        _state.value = next
        return next
    }

    fun useFallbackShell() {
        paths.ensureBaseDirs()
        _state.value = BootstrapState.FallbackShell
    }

    fun bundledAssetName(): String = "bootstrap-${paths.termuxArch}.zip"

    fun hasBundledBootstrap(): Boolean = runCatching {
        context.assets.list("")?.contains(bundledAssetName()) == true
    }.getOrDefault(false)

    fun remoteBootstrapUrl(): String {
        val repo = BuildConfig.BOOTSTRAP_REPO.trim()
        val tag = BuildConfig.BOOTSTRAP_TAG.trim()
        return "https://github.com/$repo/releases/download/$tag/${bundledAssetName()}"
    }

    suspend fun installBootstrap(customUrl: String? = null): Result<Unit> = withContext(Dispatchers.IO) {
        runCatching {
            paths.ensureBaseDirs()
            val assetName = bundledAssetName()

            if (customUrl.isNullOrBlank() && hasBundledBootstrap()) {
                _state.value = BootstrapState.Extracting(0.05f, "Extracting bundled Termux Linux ($assetName)…")
                context.assets.open(assetName).use { stream ->
                    extractBootstrapStream(stream)
                }
            } else {
                val url = customUrl?.takeIf { it.isNotBlank() } ?: remoteBootstrapUrl()
                _state.value = BootstrapState.Downloading(0f, "Downloading Openmi Termux (${paths.termuxArch})…")
                val tmpZip = File(context.cacheDir, assetName)
                downloadToFile(url, tmpZip)
                _state.value = BootstrapState.Extracting(0.05f, "Unpacking Linux environment…")
                tmpZip.inputStream().use { stream ->
                    extractBootstrapStream(stream)
                }
                tmpZip.delete()
            }

            writeDefaultProfile()
            _state.value = BootstrapState.Ready
        }.onFailure { err ->
            _state.value = BootstrapState.Error(err.message ?: "Failed to install Termux bootstrap")
        }
    }

    suspend fun resetBootstrap(): Unit = withContext(Dispatchers.IO) {
        paths.stagingPrefixDir.deleteRecursively()
        paths.prefixDir.deleteRecursively()
        paths.ensureBaseDirs()
        _state.value = BootstrapState.NotInstalled
    }

    private fun downloadToFile(url: String, dest: File) {
        val req = Request.Builder().url(url).get().build()
        http.newCall(req).execute().use { resp ->
            if (!resp.isSuccessful) {
                throw IllegalStateException(
                    "Bootstrap download failed (HTTP ${resp.code}). Run the GitHub Actions 'Build Custom Termux Bootstrap' workflow first, or continue with System Shell."
                )
            }
            val body = resp.body
            val total = body.contentLength()
            body.byteStream().use { input ->
                FileOutputStream(dest).use { out ->
                    val buf = ByteArray(32 * 1024)
                    var read: Int
                    var downloaded = 0L
                    while (input.read(buf).also { read = it } != -1) {
                        out.write(buf, 0, read)
                        downloaded += read
                        if (total > 0) {
                            val p = (downloaded.toFloat() / total.toFloat()).coerceIn(0f, 1f)
                            val mb = downloaded / (1024f * 1024f)
                            val totalMb = total / (1024f * 1024f)
                            _state.value = BootstrapState.Downloading(
                                p,
                                "Downloading Openmi Termux (%.1f / %.1f MB)…".format(mb, totalMb),
                            )
                        }
                    }
                }
            }
        }
    }

    private fun extractBootstrapStream(inputStream: InputStream) {
        val staging = paths.stagingPrefixDir
        if (staging.exists()) staging.deleteRecursively()
        staging.mkdirs()

        val symlinks = mutableListOf<Pair<String, String>>()
        val buf = ByteArray(32 * 1024)
        var extractedFiles = 0

        ZipInputStream(inputStream).use { zis ->
            while (true) {
                val entry = zis.nextEntry ?: break
                val name = entry.name
                if (name == "SYMLINKS.txt") {
                    val reader = BufferedReader(InputStreamReader(zis))
                    var line: String?
                    while (reader.readLine().also { line = it } != null) {
                        val parts = line!!.split("←")
                        if (parts.size == 2) {
                            symlinks.add(parts[0] to File(staging, parts[1]).absolutePath)
                        }
                    }
                } else {
                    val target = File(staging, name)
                    // Protect against zip-slip
                    if (!target.canonicalPath.startsWith(staging.canonicalPath)) {
                        throw SecurityException("Invalid bootstrap zip path: $name")
                    }
                    if (entry.isDirectory) {
                        target.mkdirs()
                    } else {
                        target.parentFile?.mkdirs()
                        FileOutputStream(target).use { out ->
                            var len: Int
                            while (zis.read(buf).also { len = it } > 0) {
                                out.write(buf, 0, len)
                            }
                        }
                        if (name.startsWith("bin/") ||
                            name.startsWith("libexec/") ||
                            name.startsWith("lib/apt/apt-helper") ||
                            name.startsWith("lib/apt/methods") ||
                            name.endsWith(".so")
                        ) {
                            runCatching { Os.chmod(target.absolutePath, 448) } // 0700
                                .onFailure { target.setExecutable(true, true) }
                        }
                    }
                }
                extractedFiles++
                if (extractedFiles % 40 == 0) {
                    val prog = (0.05f + (extractedFiles / 900f).coerceAtMost(0.85f))
                    _state.value = BootstrapState.Extracting(prog, "Unpacking Linux files ($extractedFiles)…")
                }
                zis.closeEntry()
            }
        }

        _state.value = BootstrapState.Extracting(0.92f, "Linking ${symlinks.size} binaries…")
        for ((oldPath, newPath) in symlinks) {
            val linkFile = File(newPath)
            linkFile.parentFile?.mkdirs()
            if (linkFile.exists()) linkFile.delete()
            runCatching { Os.symlink(oldPath, newPath) }
        }

        if (paths.prefixDir.exists()) paths.prefixDir.deleteRecursively()
        if (!staging.renameTo(paths.prefixDir)) {
            throw IllegalStateException("Failed to move staged bootstrap into ${paths.prefixDir}")
        }
        paths.tmpDir.mkdirs()
        _state.value = BootstrapState.Extracting(1.0f, "Environment ready")
    }

    private fun writeDefaultProfile() {
        val bashrc = File(paths.homeDir, ".bashrc")
        if (!bashrc.exists()) {
            bashrc.writeText(
                """
                # Openmi Embedded Termux Profile
                export PS1='\[\e[1;35m\]openmi\[\e[0m\]:\[\e[1;36m\]\w\[\e[0m\]\$ '
                export EDITOR=nano
                alias ll='ls -la'
                cd "${paths.projectsDir.absolutePath}" 2>/dev/null || true
                """.trimIndent() + "\n",
            )
        }
    }
}
