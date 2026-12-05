package com.minetallest.openmi.termux

import android.content.Context
import android.system.Os
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import okhttp3.Request
import org.apache.commons.compress.archivers.tar.TarArchiveEntry
import org.apache.commons.compress.archivers.tar.TarArchiveInputStream
import org.apache.commons.compress.compressors.gzip.GzipCompressorInputStream
import java.io.BufferedInputStream
import java.io.File
import java.io.FileOutputStream
import java.util.concurrent.TimeUnit

enum class LinuxDistro(
    val id: String,
    val displayName: String,
    val tagline: String,
    val sizeBadge: String,
    val pkgManagerName: String,
    val pkgInstallExample: String,
    val devPackCommand: String,
) {
    ALPINE(
        id = "alpine",
        displayName = "Alpine Linux 3.21",
        tagline = "Ultra-fast ~3.5 MB download · apk package manager · lowest RAM & storage",
        sizeBadge = "~3.5 MB",
        pkgManagerName = "apk",
        pkgInstallExample = "apk add python3 nodejs npm git curl",
        devPackCommand = "apk update && apk add --no-cache bash git curl jq python3 py3-pip nodejs npm ripgrep zip unzip openssh-client ca-certificates nano",
    ),
    UBUNTU(
        id = "ubuntu",
        displayName = "Ubuntu 24.04 LTS",
        tagline = "Full glibc Linux · apt package manager · broadest Python & Node wheel compatibility",
        sizeBadge = "~28 MB",
        pkgManagerName = "apt",
        pkgInstallExample = "apt-get update && apt-get install -y python3 nodejs npm git curl",
        devPackCommand = "export DEBIAN_FRONTEND=noninteractive && apt-get update && apt-get install -y --no-install-recommends bash git curl jq python3 python3-pip nodejs npm ripgrep zip unzip openssh-client ca-certificates nano",
    );

    companion object {
        fun fromId(id: String): LinuxDistro = entries.firstOrNull { it.id == id } ?: ALPINE
    }
}

sealed interface BootstrapState {
    data object Checking : BootstrapState
    data object NotInstalled : BootstrapState
    data class Downloading(val progress: Float, val message: String) : BootstrapState
    data class Extracting(val progress: Float, val message: String) : BootstrapState
    data class Configuring(val message: String) : BootstrapState
    data object Ready : BootstrapState
    data object FallbackShell : BootstrapState
    data class Error(val message: String) : BootstrapState
}

/**
 * Downloads, extracts, and configures an official upstream Linux rootfs (Alpine 3.21 or
 * Ubuntu 24.04 LTS) inside Openmi's app data directory to run unrooted via bundled `libproot.so`.
 *
 * Eliminates the need for custom Termux bootstrap compilation — users and the AI agent can
 * install any package (`python3`, `nodejs`, `git`, `ripgrep`, etc.) directly via `apk` or `apt`.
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

    fun hasBundledBootstrap(): Boolean = false

    suspend fun installBootstrap(customUrl: String? = null): Result<Unit> =
        installLinux(distro = LinuxDistro.ALPINE, customUrl = customUrl, installDevPack = true, shellEngine = null)

    suspend fun installLinux(
        distro: LinuxDistro,
        customUrl: String? = null,
        installDevPack: Boolean = true,
        shellEngine: OpenmiShellEngine? = null,
    ): Result<Unit> = withContext(Dispatchers.IO) {
        runCatching {
            paths.ensureBaseDirs()
            if (!paths.hasProot) {
                throw IllegalStateException(
                    "Bundled PRoot runtime (libproot.so) is missing from this APK build (${paths.termuxArch}). Build the APK via GitHub Actions so PRoot is included."
                )
            }

            _state.value = BootstrapState.Downloading(0f, "Resolving latest ${distro.displayName} image…")
            val url = customUrl?.trim()?.takeIf { it.isNotBlank() } ?: resolveDistroUrl(distro)

            _state.value = BootstrapState.Downloading(0.02f, "Downloading ${distro.displayName} (${paths.termuxArch})…")
            val tmpTarGz = File(context.cacheDir, "openmi-linux-${distro.id}.tar.gz")
            downloadToFile(url, tmpTarGz, distro.displayName)

            _state.value = BootstrapState.Extracting(0.05f, "Extracting ${distro.displayName} rootfs…")
            extractTarGzRootfs(tmpTarGz)
            tmpTarGz.delete()

            configureRootfs(distro)

            if (installDevPack && shellEngine != null) {
                _state.value = BootstrapState.Configuring("Installing AI dev tools (git, curl, jq, python3, node, ripgrep)…")
                val res = shellEngine.runCommand(
                    command = distro.devPackCommand,
                    cwd = paths.projectsDir,
                    timeoutMs = 300_000L,
                    onOutputChunk = { chunk ->
                        val lastLine = chunk.lineSequence().map { it.trim() }.lastOrNull { it.isNotEmpty() }
                        if (!lastLine.isNullOrBlank()) {
                            _state.value = BootstrapState.Configuring(lastLine.take(96))
                        }
                    },
                )
                if (res.exitCode != 0) {
                    // Keep the installed Linux rootfs usable even if optional dev pack hits a transient network glitch
                    _state.value = BootstrapState.Configuring("Base Linux ready (dev pack partial: exit ${res.exitCode})")
                }
            }

            _state.value = BootstrapState.Ready
        }.onFailure { err ->
            _state.value = BootstrapState.Error(err.message ?: "Failed to install Linux environment")
        }
    }

    suspend fun installAiDevPack(shellEngine: OpenmiShellEngine): Result<Unit> = withContext(Dispatchers.IO) {
        runCatching {
            if (!paths.isLinuxRootfsInstalled) {
                throw IllegalStateException("Install Linux first before installing AI dev tools.")
            }
            val distro = LinuxDistro.fromId(paths.installedDistroId)
            _state.value = BootstrapState.Configuring("Installing AI dev tools via ${distro.pkgManagerName}…")
            val res = shellEngine.runCommand(
                command = distro.devPackCommand,
                cwd = paths.projectsDir,
                timeoutMs = 300_000L,
                onOutputChunk = { chunk ->
                    val lastLine = chunk.lineSequence().map { it.trim() }.lastOrNull { it.isNotEmpty() }
                    if (!lastLine.isNullOrBlank()) {
                        _state.value = BootstrapState.Configuring(lastLine.take(96))
                    }
                },
            )
            if (res.exitCode != 0) {
                throw IllegalStateException("Package install exited with code ${res.exitCode}")
            }
            _state.value = BootstrapState.Ready
        }.onFailure { err ->
            _state.value = BootstrapState.Ready
        }
    }

    suspend fun resetBootstrap(): Unit = withContext(Dispatchers.IO) {
        paths.stagingRootfsDir.deleteRecursively()
        paths.rootfsDir.deleteRecursively()
        paths.stagingPrefixDir.deleteRecursively()
        paths.prefixDir.deleteRecursively()
        paths.ensureBaseDirs()
        _state.value = BootstrapState.NotInstalled
    }

    private fun resolveDistroUrl(distro: LinuxDistro): String = when (distro) {
        LinuxDistro.ALPINE -> {
            val arch = paths.alpineArch
            val baseUrl = "https://dl-cdn.alpinelinux.org/alpine/v3.21/releases/$arch"
            val fallback = "$baseUrl/alpine-minirootfs-3.21.10-$arch.tar.gz"
            runCatching {
                val req = Request.Builder().url("$baseUrl/latest-releases.yaml").get().build()
                http.newCall(req).execute().use { resp ->
                    if (!resp.isSuccessful) return@runCatching fallback
                    val body = resp.body?.string().orEmpty()
                    val match = Regex("""file:\s*(alpine-minirootfs-[^\s]+\.tar\.gz)""").find(body)
                    val fileName = match?.groupValues?.getOrNull(1)
                    if (!fileName.isNullOrBlank()) "$baseUrl/$fileName" else fallback
                }
            }.getOrDefault(fallback)
        }
        LinuxDistro.UBUNTU -> {
            val arch = paths.ubuntuArch
            val baseUrl = "https://cdimage.ubuntu.com/ubuntu-base/releases/24.04/release"
            val fallback = "$baseUrl/ubuntu-base-24.04.5-base-$arch.tar.gz"
            runCatching {
                val req = Request.Builder().url("$baseUrl/SHA256SUMS").get().build()
                http.newCall(req).execute().use { resp ->
                    if (!resp.isSuccessful) return@runCatching fallback
                    val body = resp.body?.string().orEmpty()
                    val matches = Regex("""ubuntu-base-24\.04\.\d+-base-$arch\.tar\.gz""").findAll(body)
                        .map { it.value }
                        .toList()
                    val latest = matches.lastOrNull()
                    if (!latest.isNullOrBlank()) "$baseUrl/$latest" else fallback
                }
            }.getOrDefault(fallback)
        }
    }

    private fun downloadToFile(url: String, dest: File, label: String) {
        val req = Request.Builder().url(url).get().build()
        http.newCall(req).execute().use { resp ->
            if (!resp.isSuccessful) {
                throw IllegalStateException("Download failed for $label (HTTP ${resp.code}). Check your internet connection.")
            }
            val body = resp.body ?: throw IllegalStateException("Empty response body from $url")
            val total = body.contentLength()
            var readTotal = 0L
            val buf = ByteArray(16 * 1024)
            body.byteStream().use { input ->
                FileOutputStream(dest).use { out ->
                    while (true) {
                        val n = input.read(buf)
                        if (n <= 0) break
                        out.write(buf, 0, n)
                        readTotal += n
                        val frac = if (total > 0) (readTotal.toFloat() / total.toFloat()).coerceIn(0f, 1f) else 0.35f
                        val mb = readTotal / (1024.0 * 1024.0)
                        val totalMb = if (total > 0) " / %.1f MB".format(total / (1024.0 * 1024.0)) else ""
                        _state.value = BootstrapState.Downloading(frac, "Downloading $label (%.1f MB%s)…".format(mb, totalMb))
                    }
                }
            }
        }
    }

    private fun extractTarGzRootfs(tarGzFile: File) {
        val staging = paths.stagingRootfsDir
        if (staging.exists()) staging.deleteRecursively()
        staging.mkdirs()

        val stagingCanon = staging.canonicalPath
        val deferredLinks = mutableListOf<Pair<String, File>>() // target -> linkPath
        val deferredHardLinks = mutableListOf<Pair<File, File>>() // targetFile -> linkPath
        val buffer = ByteArray(16 * 1024)
        var entryCount = 0

        tarGzFile.inputStream().use { rawIn ->
            BufferedInputStream(rawIn, 32 * 1024).use { bufIn ->
                GzipCompressorInputStream(bufIn).use { gzIn ->
                    TarArchiveInputStream(gzIn).use { tar ->
                        var entry: TarArchiveEntry? = tar.nextEntry
                        while (entry != null) {
                            val rawName = entry.name.trimStart('/').removePrefix("./")
                            if (rawName.isNotBlank() && rawName != ".") {
                                val outFile = File(staging, rawName)
                                val outCanon = outFile.canonicalPath
                                if (outCanon != stagingCanon && !outCanon.startsWith("$stagingCanon/")) {
                                    throw SecurityException("Blocked unsafe tar entry: ${entry.name}")
                                }

                                when {
                                    entry.isDirectory -> {
                                        outFile.mkdirs()
                                        applyMode(outFile, entry.mode, isDir = true)
                                    }
                                    entry.isSymbolicLink -> {
                                        outFile.parentFile?.mkdirs()
                                        deferredLinks.add(entry.linkName to outFile)
                                    }
                                    entry.isLink -> {
                                        val linkTargetName = entry.linkName.trimStart('/').removePrefix("./")
                                        val targetFile = File(staging, linkTargetName)
                                        outFile.parentFile?.mkdirs()
                                        deferredHardLinks.add(targetFile to outFile)
                                    }
                                    entry.isFile -> {
                                        outFile.parentFile?.mkdirs()
                                        if (outFile.exists()) outFile.delete()
                                        FileOutputStream(outFile).use { fos ->
                                            while (true) {
                                                val n = tar.read(buffer)
                                                if (n <= 0) break
                                                fos.write(buffer, 0, n)
                                            }
                                        }
                                        applyMode(outFile, entry.mode, isDir = false)
                                    }
                                    // Device nodes / FIFOs are skipped safely (PRoot bind-mounts /dev)
                                }

                                entryCount++
                                if (entryCount % 120 == 0) {
                                    val p = (0.1f + (entryCount.toFloat() / 6000f) * 0.8f).coerceAtMost(0.92f)
                                    _state.value = BootstrapState.Extracting(p, "Unpacking Linux ($entryCount files)…")
                                }
                            }
                            entry = tar.nextEntry
                        }
                    }
                }
            }
        }

        _state.value = BootstrapState.Extracting(0.94f, "Creating symlinks (${deferredLinks.size})…")
        for ((target, linkFile) in deferredLinks) {
            runCatching {
                if (linkFile.exists() || isSymlink(linkFile)) linkFile.delete()
                linkFile.parentFile?.mkdirs()
                Os.symlink(target, linkFile.absolutePath)
            }
        }
        for ((targetFile, linkFile) in deferredHardLinks) {
            runCatching {
                if (linkFile.exists()) linkFile.delete()
                linkFile.parentFile?.mkdirs()
                if (targetFile.exists()) {
                    runCatching { Os.link(targetFile.absolutePath, linkFile.absolutePath) }
                        .onFailure { targetFile.copyTo(linkFile, overwrite = true) }
                }
            }
        }

        _state.value = BootstrapState.Extracting(0.98f, "Finalizing Linux rootfs…")
        if (paths.rootfsDir.exists()) paths.rootfsDir.deleteRecursively()
        if (!staging.renameTo(paths.rootfsDir)) {
            throw IllegalStateException("Failed to move staged Linux rootfs into ${paths.rootfsDir}")
        }
    }

    private fun configureRootfs(distro: LinuxDistro) {
        val rootfs = paths.rootfsDir
        paths.distroMarkerFile.writeText(distro.id)

        // Ensure mountpoints exist inside rootfs
        listOf("dev", "proc", "sys", "tmp", "workspace", "home/openmi", "root", "etc/profile.d").forEach { rel ->
            File(rootfs, rel).mkdirs()
        }

        // Write reliable DNS servers so apk / apt / curl / git resolve domains inside PRoot
        val resolv = File(rootfs, "etc/resolv.conf")
        runCatching { if (resolv.exists() || isSymlink(resolv)) resolv.delete() }
        resolv.writeText(
            """
            nameserver 1.1.1.1
            nameserver 8.8.8.8
            """.trimIndent() + "\n"
        )

        // Configure clean login profile
        val openmiProfile = File(rootfs, "etc/profile.d/openmi.sh")
        openmiProfile.writeText(
            """
            export HOME=/root
            export TMPDIR=/tmp
            export OPENMI_ANDROID=1
            export OPENMI_WORKSPACE=/workspace
            export PATH="/usr/local/sbin:/usr/local/bin:/usr/sbin:/usr/bin:/sbin:/bin"
            export PS1='\[\e[1;36m\]openmi\[\e[0m\]:\[\e[1;34m\]\w\[\e[0m\]\$ '
            """.trimIndent() + "\n"
        )
        runCatching { Os.chmod(openmiProfile.absolutePath, 0b110_100_100) }
    }

    private fun applyMode(file: File, tarMode: Int, isDir: Boolean) {
        // Ensure owner always has rwx on dirs and rw on files so unrooted app can manage rootfs
        val safeMode = if (isDir) (tarMode and 0b111_111_111) or 0b111_000_000 else (tarMode and 0b111_111_111) or 0b110_000_000
        runCatching { Os.chmod(file.absolutePath, safeMode) }
    }

    private fun isSymlink(file: File): Boolean = runCatching {
        val st = Os.lstat(file.absolutePath)
        (st.st_mode and 0xF000) == 0xA000
    }.getOrDefault(false)
}
