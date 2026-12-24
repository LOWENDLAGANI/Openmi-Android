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
import java.net.URI
import java.security.MessageDigest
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
    data class ReadyWithWarning(val message: String) : BootstrapState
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
        if (paths.isTermuxPrefixPresent && !TermuxPathPatcher.isPatched(paths.prefixDir, paths.termuxPrefixAppId)) {
            runCatching {
                TermuxPathPatcher.patchPrefix(paths.prefixDir, paths.termuxPrefixAppId)
            }
        }
        val next = if (paths.isBootstrapInstalled) BootstrapState.Ready else BootstrapState.NotInstalled
        _state.value = next
        return next
    }

    /**
     * Extracts a Termux bootstrap zip archive into `files/usr` (handling `SYMLINKS.txt` and
     * executable modes) and runs [TermuxPathPatcher.patchPrefix] in-place so the prefix runs
     * natively under `TERMUX_PREFIX_APP_ID` with zero PRoot overhead.
     */
    suspend fun installTermuxBootstrapZip(bootstrapZip: File): Result<Unit> = withContext(Dispatchers.IO) {
        runCatching {
            paths.ensureBaseDirs()
            if (!bootstrapZip.isFile) {
                throw IllegalArgumentException("Termux bootstrap zip not found: ${bootstrapZip.absolutePath}")
            }
            val staging = paths.stagingPrefixDir
            if (staging.exists()) staging.deleteRecursively()
            staging.mkdirs()

            _state.value = BootstrapState.Extracting(0.05f, "Extracting native Termux bootstrap…")
            val stagingCanon = staging.canonicalPath
            val symlinks = mutableListOf<Pair<String, String>>() // target -> linkPath
            val buffer = ByteArray(16 * 1024)
            var entryCount = 0

            java.util.zip.ZipInputStream(BufferedInputStream(bootstrapZip.inputStream(), 32 * 1024)).use { zis ->
                while (true) {
                    val entry = zis.nextEntry ?: break
                    val rawName = entry.name.trimStart('/').removePrefix("./")
                    if (rawName.isNotBlank() && rawName != ".") {
                        if (entryCount >= MAX_TAR_ENTRIES) {
                            throw SecurityException("Blocked Termux bootstrap zip with too many entries (>$MAX_TAR_ENTRIES).")
                        }
                        if (rawName == "SYMLINKS.txt") {
                            val text = zis.bufferedReader(Charsets.UTF_8).readText()
                            text.lineSequence().forEach { line ->
                                val parts = line.split("←")
                                if (parts.size == 2) {
                                    symlinks += parts[0].trim() to parts[1].trim().removePrefix("./")
                                }
                            }
                        } else {
                            val outFile = File(staging, rawName)
                            val outCanon = outFile.canonicalPath
                            if (outCanon != stagingCanon && !outCanon.startsWith("$stagingCanon/")) {
                                throw SecurityException("Blocked unsafe bootstrap zip entry: ${entry.name}")
                            }
                            if (entry.isDirectory) {
                                outFile.mkdirs()
                            } else {
                                outFile.parentFile?.mkdirs()
                                if (outFile.exists()) outFile.delete()
                                FileOutputStream(outFile).use { fos ->
                                    while (true) {
                                        val n = zis.read(buffer)
                                        if (n <= 0) break
                                        fos.write(buffer, 0, n)
                                    }
                                }
                                val isExec = rawName.startsWith("bin/") ||
                                    rawName.startsWith("libexec/") ||
                                    rawName.endsWith(".so") ||
                                    rawName.contains(".so.")
                                applyMode(outFile, if (isExec) 0b111_101_101 else 0b110_100_100, isDir = false)
                            }
                        }
                        entryCount++
                        if (entryCount % 120 == 0) {
                            val p = (0.1f + (entryCount.toFloat() / 4000f) * 0.65f).coerceAtMost(0.75f)
                            _state.value = BootstrapState.Extracting(p, "Unpacking Termux ($entryCount files)…")
                        }
                    }
                    zis.closeEntry()
                }
            }

            _state.value = BootstrapState.Extracting(0.8f, "Creating symlinks (${symlinks.size})…")
            for ((target, relLink) in symlinks) {
                val linkFile = File(staging, relLink)
                val linkCanon = linkFile.parentFile?.canonicalPath.orEmpty()
                if (linkCanon != stagingCanon && !linkCanon.startsWith("$stagingCanon/")) continue
                runCatching {
                    linkFile.parentFile?.mkdirs()
                    if (linkFile.exists() || isSymlink(linkFile)) linkFile.delete()
                    Os.symlink(target, linkFile.absolutePath)
                }
            }

            _state.value = BootstrapState.Configuring("Patching Termux prefix paths for ${paths.termuxPrefixAppId}…")
            TermuxPathPatcher.patchPrefix(
                prefixDir = staging,
                targetAppId = paths.termuxPrefixAppId,
                force = true,
            )

            File(staging, "tmp").mkdirs()
            if (paths.prefixDir.exists()) paths.prefixDir.deleteRecursively()
            if (!staging.renameTo(paths.prefixDir)) {
                throw IllegalStateException("Failed to move staged Termux prefix into ${paths.prefixDir}")
            }
            _state.value = BootstrapState.Ready
        }.onFailure { err ->
            _state.value = BootstrapState.Error(err.message ?: "Failed to install Termux bootstrap")
        }
    }

    fun dismissWarning() {
        if (_state.value is BootstrapState.ReadyWithWarning) {
            _state.value = BootstrapState.Ready
        }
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
            val trimmedCustom = customUrl?.trim()?.takeIf { it.isNotBlank() }
            val resolved = if (trimmedCustom != null) {
                ResolvedDistroImage(url = validateCustomRootfsUrl(trimmedCustom), expectedSha256 = null)
            } else {
                resolveDistroImage(distro)
            }

            _state.value = BootstrapState.Downloading(0.02f, "Downloading ${distro.displayName} (${paths.termuxArch})…")
            val tmpTarGz = File(context.cacheDir, "openmi-linux-${distro.id}.tar.gz")
            try {
                downloadToFile(resolved.url, tmpTarGz, distro.displayName)

                if (resolved.expectedSha256 != null) {
                    _state.value = BootstrapState.Downloading(1f, "Verifying SHA-256 checksum…")
                    verifySha256(tmpTarGz, resolved.expectedSha256, distro.displayName)
                }

                _state.value = BootstrapState.Extracting(0.05f, "Extracting ${distro.displayName} rootfs…")
                extractTarGzRootfs(tmpTarGz)
            } finally {
                tmpTarGz.delete()
            }

            configureRootfs(distro)

            var devPackWarning: String? = null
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
                    devPackWarning = "Base Linux ready, but AI dev pack partially failed (exit ${res.exitCode})."
                }
            }

            _state.value = if (devPackWarning != null) {
                BootstrapState.ReadyWithWarning(devPackWarning)
            } else {
                BootstrapState.Ready
            }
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
            val msg = err.message ?: "Failed to install AI dev tools"
            _state.value = if (paths.isLinuxRootfsInstalled) {
                BootstrapState.ReadyWithWarning(msg)
            } else {
                BootstrapState.Error(msg)
            }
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

    private data class ResolvedDistroImage(
        val url: String,
        val expectedSha256: String?,
    )

    private fun resolveDistroImage(distro: LinuxDistro): ResolvedDistroImage = when (distro) {
        LinuxDistro.ALPINE -> {
            val arch = paths.alpineArch
            val baseUrl = "https://dl-cdn.alpinelinux.org/alpine/v3.21/releases/$arch"
            val req = Request.Builder().url("$baseUrl/latest-releases.yaml").get().build()
            val parsed = http.newCall(req).execute().use { resp ->
                if (!resp.isSuccessful) {
                    throw IllegalStateException("Failed to fetch Alpine release metadata (HTTP ${resp.code}).")
                }
                parseAlpineLatestReleases(resp.body?.string().orEmpty(), arch)
            } ?: throw IllegalStateException("Could not resolve Alpine minirootfs release for $arch.")

            val fileName = parsed.first
            val url = "$baseUrl/$fileName"
            val sha256 = parsed.second ?: fetchStandaloneSha256("$url.sha256")
                ?: throw IllegalStateException("Could not verify Alpine rootfs SHA-256 checksum from upstream.")
            ResolvedDistroImage(url = url, expectedSha256 = sha256)
        }
        LinuxDistro.UBUNTU -> {
            val arch = paths.ubuntuArch
            val baseUrl = "https://cdimage.ubuntu.com/ubuntu-base/releases/24.04/release"
            val req = Request.Builder().url("$baseUrl/SHA256SUMS").get().build()
            val parsed = http.newCall(req).execute().use { resp ->
                if (!resp.isSuccessful) {
                    throw IllegalStateException("Failed to fetch Ubuntu SHA256SUMS (HTTP ${resp.code}).")
                }
                parseUbuntuSha256Sums(resp.body?.string().orEmpty(), arch)
            } ?: throw IllegalStateException("Could not resolve Ubuntu rootfs checksum from SHA256SUMS for $arch.")
            ResolvedDistroImage(url = "$baseUrl/${parsed.first}", expectedSha256 = parsed.second)
        }
    }

    private fun fetchStandaloneSha256(url: String): String? = runCatching {
        val req = Request.Builder().url(url).get().build()
        http.newCall(req).execute().use { resp ->
            if (!resp.isSuccessful) return@runCatching null
            Regex("""\b([0-9a-fA-F]{64})\b""").find(resp.body?.string().orEmpty())
                ?.groupValues?.getOrNull(1)?.lowercase()
        }
    }.getOrNull()

    private fun downloadToFile(url: String, dest: File, label: String) {
        validateCustomRootfsUrl(url)
        val req = Request.Builder().url(url).get().build()
        http.newCall(req).execute().use { resp ->
            if (!resp.isSuccessful) {
                throw IllegalStateException("Download failed for $label (HTTP ${resp.code}). Check your internet connection.")
            }
            val finalUrl = resp.request.url
            if (!finalUrl.isHttps || finalUrl.host.lowercase() !in ALLOWED_CUSTOM_ROOTFS_HOSTS) {
                throw SecurityException("Blocked redirect to untrusted rootfs host: ${finalUrl.host}")
            }
            val body = resp.body ?: throw IllegalStateException("Empty response body from $url")
            val total = body.contentLength()
            if (total > MAX_ROOTFS_DOWNLOAD_BYTES) {
                throw SecurityException(
                    "Rootfs archive exceeds maximum allowed size (${MAX_ROOTFS_DOWNLOAD_BYTES / (1024 * 1024)} MB).",
                )
            }
            var readTotal = 0L
            val buf = ByteArray(16 * 1024)
            body.byteStream().use { input ->
                FileOutputStream(dest).use { out ->
                    while (true) {
                        val n = input.read(buf)
                        if (n <= 0) break
                        readTotal += n
                        if (readTotal > MAX_ROOTFS_DOWNLOAD_BYTES) {
                            throw SecurityException(
                                "Rootfs download exceeded maximum allowed size (${MAX_ROOTFS_DOWNLOAD_BYTES / (1024 * 1024)} MB).",
                            )
                        }
                        out.write(buf, 0, n)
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
        var extractedBytes = 0L

        tarGzFile.inputStream().use { rawIn ->
            BufferedInputStream(rawIn, 32 * 1024).use { bufIn ->
                GzipCompressorInputStream(bufIn).use { gzIn ->
                    TarArchiveInputStream(gzIn).use { tar ->
                        var entry: TarArchiveEntry? = tar.nextEntry
                        while (entry != null) {
                            val rawName = entry.name.trimStart('/').removePrefix("./")
                            if (rawName.isNotBlank() && rawName != ".") {
                                if (entryCount >= MAX_TAR_ENTRIES) {
                                    throw SecurityException("Blocked rootfs archive with too many entries (>$MAX_TAR_ENTRIES).")
                                }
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
                                        validateSymlinkTarget(staging, outFile, entry.linkName)
                                        outFile.parentFile?.mkdirs()
                                        deferredLinks.add(entry.linkName to outFile)
                                    }
                                    entry.isLink -> {
                                        val linkTargetName = entry.linkName.trimStart('/').removePrefix("./")
                                        val targetFile = File(staging, linkTargetName)
                                        val targetCanon = targetFile.canonicalPath
                                        if (targetCanon != stagingCanon && !targetCanon.startsWith("$stagingCanon/")) {
                                            throw SecurityException("Blocked unsafe tar hardlink target: ${entry.linkName}")
                                        }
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
                                                extractedBytes += n
                                                if (extractedBytes > MAX_ROOTFS_EXTRACTED_BYTES) {
                                                    throw SecurityException(
                                                        "Rootfs archive exceeded maximum extracted size (${MAX_ROOTFS_EXTRACTED_BYTES / (1024 * 1024)} MB).",
                                                    )
                                                }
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

    companion object {
        const val MAX_ROOTFS_DOWNLOAD_BYTES: Long = 250L * 1024L * 1024L
        const val MAX_ROOTFS_EXTRACTED_BYTES: Long = 1024L * 1024L * 1024L
        const val MAX_TAR_ENTRIES: Int = 100_000

        val ALLOWED_CUSTOM_ROOTFS_HOSTS: Set<String> = setOf(
            "dl-cdn.alpinelinux.org",
            "cdimage.ubuntu.com",
            "releases.ubuntu.com",
            "cloud-images.ubuntu.com",
            "images.linuxcontainers.org",
            "github.com",
            "objects.githubusercontent.com",
            "release-assets.githubusercontent.com",
        )

        private val BLOCKED_SYMLINK_TOP_DIRS: Set<String> = setOf(
            "data", "storage", "sdcard", "system", "vendor", "apex", "product", "mnt", "odm", "oem",
        )

        fun validateCustomRootfsUrl(rawUrl: String): String {
            val trimmed = rawUrl.trim()
            val uri = runCatching { URI(trimmed) }.getOrNull()
                ?: throw SecurityException("Invalid custom rootfs URL.")
            if (!uri.scheme.equals("https", ignoreCase = true)) {
                throw SecurityException("Custom rootfs URL must use HTTPS.")
            }
            val host = uri.host?.lowercase().orEmpty()
            if (host.isBlank() || host !in ALLOWED_CUSTOM_ROOTFS_HOSTS) {
                throw SecurityException(
                    "Untrusted custom rootfs host '$host'. Allowed hosts: ${ALLOWED_CUSTOM_ROOTFS_HOSTS.sorted().joinToString(", ")}.",
                )
            }
            if (!uri.userInfo.isNullOrBlank()) {
                throw SecurityException("Custom rootfs URL must not contain credentials.")
            }
            return trimmed
        }

        /**
         * Parses Ubuntu's `SHA256SUMS` file and returns `(fileName, sha256Hex)` for the latest
         * `ubuntu-base-24.04.X-base-<arch>.tar.gz` entry.
         */
        fun parseUbuntuSha256Sums(body: String, arch: String): Pair<String, String>? {
            val regex = Regex(
                """^([0-9a-fA-F]{64})\s+\*?(ubuntu-base-24\.04\.\d+-base-${Regex.escape(arch)}\.tar\.gz)\s*$""",
                RegexOption.MULTILINE,
            )
            val match = regex.findAll(body).lastOrNull() ?: return null
            val sha = match.groupValues[1].lowercase()
            val fileName = match.groupValues[2]
            return fileName to sha
        }

        /**
         * Parses Alpine's `latest-releases.yaml` and returns `(fileName, sha256Hex?)` for the
         * `alpine-minirootfs` entry matching [arch].
         */
        fun parseAlpineLatestReleases(body: String, arch: String): Pair<String, String?>? {
            val blocks = body.split(Regex("""(?m)^-\s+"""))
            val fileRegex = Regex("""file:\s*(alpine-minirootfs-[^\s]+-${Regex.escape(arch)}\.tar\.gz)""")
            val shaRegex = Regex("""sha256:\s*([0-9a-fA-F]{64})""")
            for (block in blocks) {
                val fileMatch = fileRegex.find(block) ?: continue
                val fileName = fileMatch.groupValues[1]
                val sha = shaRegex.find(block)?.groupValues?.getOrNull(1)?.lowercase()
                return fileName to sha
            }
            val fallbackFile = Regex("""file:\s*(alpine-minirootfs-[^\s]+\.tar\.gz)""").find(body)
                ?.groupValues?.getOrNull(1) ?: return null
            return fallbackFile to null
        }

        fun computeSha256(file: File): String {
            val md = MessageDigest.getInstance("SHA-256")
            val buf = ByteArray(16 * 1024)
            file.inputStream().use { input ->
                while (true) {
                    val n = input.read(buf)
                    if (n <= 0) break
                    md.update(buf, 0, n)
                }
            }
            return md.digest().joinToString("") { "%02x".format(it) }
        }

        fun verifySha256(file: File, expectedHex: String, label: String = file.name) {
            val expected = expectedHex.trim().lowercase()
            if (!Regex("""^[0-9a-f]{64}$""").matches(expected)) {
                throw SecurityException("Invalid expected SHA-256 digest for $label.")
            }
            val actual = computeSha256(file)
            if (actual != expected) {
                file.delete()
                throw SecurityException(
                    "SHA-256 checksum mismatch for $label (expected ${expected.take(16)}…, got ${actual.take(16)}…).",
                )
            }
        }

        /**
         * Validates that a symlink inside a rootfs tar archive cannot escape [stagingDir] or point
         * to Android host/app paths (e.g. `/data/...`, `/storage/...`, `../../../...`).
         */
        fun validateSymlinkTarget(stagingDir: File, linkFile: File, target: String) {
            if (target.isBlank() || target.contains('\u0000')) {
                throw SecurityException("Blocked invalid symlink target in rootfs archive.")
            }
            val stagingCanon = stagingDir.canonicalPath
            if (target.startsWith("/")) {
                val normalized = ArrayDeque<String>()
                for (part in target.split('/')) {
                    when (part) {
                        "", "." -> Unit
                        ".." -> {
                            if (normalized.isEmpty()) {
                                throw SecurityException("Blocked symlink escaping rootfs: $target")
                            }
                            normalized.removeLast()
                        }
                        else -> normalized.addLast(part)
                    }
                }
                val topDir = normalized.firstOrNull()?.lowercase().orEmpty()
                if (topDir in BLOCKED_SYMLINK_TOP_DIRS || target.startsWith(stagingCanon)) {
                    throw SecurityException("Blocked symlink targeting Android host path: $target")
                }
            } else {
                val linkParent = linkFile.parentFile ?: stagingDir
                val resolved = File(linkParent, target).canonicalPath
                if (resolved != stagingCanon && !resolved.startsWith("$stagingCanon${File.separator}")) {
                    throw SecurityException("Blocked relative symlink escaping rootfs: $target")
                }
            }
        }
    }
}
