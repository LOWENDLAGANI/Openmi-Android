package com.minetallest.openmi.termux

import android.content.Context
import android.os.Build
import com.minetallest.openmi.BuildConfig
import java.io.File

/** Active execution runtime resolved by [OpenmiPaths]. */
enum class ShellMode {
    NATIVE_TERMUX,
    PROOT,
    ANDROID_SH,
}

/**
 * Canonical filesystem paths, shell resolution, environment builders, and PRoot fallback helpers
 * for Openmi's on-device Linux runtime.
 *
 * Resolution priority:
 * 1. **Primary — Native Termux prefix:** `files/usr/bin/{bash,sh,login}` (when extracted & patched).
 * 2. **Fallback — PRoot (`libproot.so`) + Alpine/Ubuntu rootfs:** when native Termux isn't installed
 *    or when a command explicitly requests PRoot/glibc mode.
 * 3. **Last resort — Android `/system/bin/sh`.**
 */
class OpenmiPaths(context: Context) {
    val appPackage: String = context.packageName
    val termuxPrefixAppId: String = BuildConfig.TERMUX_PREFIX_APP_ID
    val filesDir: File = context.filesDir
    val nativeLibDir: File = File(context.applicationInfo.nativeLibraryDir)

    // Bundled PRoot binaries extracted by Android from jniLibs/<abi>/ (optional fallback / glibc mode)
    val prootBin: File = File(nativeLibDir, "libproot.so")
    val prootLoaderBin: File = File(nativeLibDir, "libproot-loader.so")

    // On-device official Linux rootfs (Alpine / Ubuntu via PRoot fallback)
    val rootfsDir: File = File(filesDir, "rootfs")
    val stagingRootfsDir: File = File(filesDir, "rootfs-staging")
    val distroMarkerFile: File = File(rootfsDir, ".openmi_distro")

    // Primary Native Termux prefix paths (in-place patched to TERMUX_PREFIX_APP_ID)
    val prefixDir: File = File(filesDir, "usr")
    val stagingPrefixDir: File = File(filesDir, "usr-staging")
    val binDir: File = File(prefixDir, "bin")
    val libDir: File = File(prefixDir, "lib")
    val etcDir: File = File(prefixDir, "etc")
    val prefixTmpDir: File = File(prefixDir, "tmp")
    val tmpDir: File = File(filesDir, "tmp")
    val homeDir: File = File(filesDir, "home")
    val projectsDir: File = File(homeDir, "projects")
    val memoryFile: File = File(homeDir, ".openmi_memory.md")

    val bashFile: File = File(binDir, "bash")
    val shFile: File = File(binDir, "sh")
    val loginFile: File = File(binDir, "login")

    fun ensureBaseDirs() {
        homeDir.mkdirs()
        projectsDir.mkdirs()
        tmpDir.mkdirs()
        if (prefixDir.exists()) {
            prefixTmpDir.mkdirs()
        }
    }

    val isTermuxPatchCompatible: Boolean
        get() = termuxPrefixAppId.length == TermuxPathPatcher.TERMUX_PACKAGE.length &&
            termuxPrefixAppId.all { it.code in 0x21..0x7E && it != '/' }

    val hasProot: Boolean
        get() = prootBin.exists() && prootBin.canExecute()

    val isLinuxRootfsInstalled: Boolean
        get() = hasProot && (
            File(rootfsDir, "bin/sh").exists() ||
                File(rootfsDir, "usr/bin/sh").exists() ||
                File(rootfsDir, "bin/busybox").exists()
            )

    /** True when a Termux shell binary is present under `files/usr/bin`. */
    val isTermuxPrefixPresent: Boolean
        get() = (bashFile.exists() && bashFile.canExecute()) ||
            (shFile.exists() && shFile.canExecute()) ||
            (loginFile.exists() && loginFile.canExecute())

    /** True when the primary native Termux prefix is extracted and in-place patched. */
    val isNativeTermuxInstalled: Boolean
        get() = isTermuxPrefixPresent && TermuxPathPatcher.isPatched(prefixDir, termuxPrefixAppId)

    @Deprecated("Use isNativeTermuxInstalled", ReplaceWith("isNativeTermuxInstalled"))
    val isLegacyTermuxInstalled: Boolean
        get() = isTermuxPrefixPresent

    val isBootstrapInstalled: Boolean
        get() = isNativeTermuxInstalled || isLinuxRootfsInstalled

    /** Resolves which runtime executes a command, honoring an explicit PRoot/glibc request. */
    fun resolveShellMode(forceProot: Boolean = false): ShellMode = when {
        forceProot && isLinuxRootfsInstalled -> ShellMode.PROOT
        isNativeTermuxInstalled -> ShellMode.NATIVE_TERMUX
        isLinuxRootfsInstalled -> ShellMode.PROOT
        else -> ShellMode.ANDROID_SH
    }

    val activeShellMode: ShellMode
        get() = resolveShellMode(forceProot = false)

    val installedDistroId: String
        get() = when {
            isNativeTermuxInstalled -> "termux"
            isLinuxRootfsInstalled -> runCatching { distroMarkerFile.readText().trim() }
                .getOrDefault("")
                .ifBlank { "linux" }
            else -> ""
        }

    /** Shell path inside the PRoot Linux rootfs (prefers bash if installed, else /bin/sh). */
    val guestShellPath: String
        get() = when {
            File(rootfsDir, "bin/bash").exists() -> "/bin/bash"
            File(rootfsDir, "usr/bin/bash").exists() -> "/usr/bin/bash"
            else -> "/bin/sh"
        }

    val nativeTermuxShellPath: String
        get() = when {
            bashFile.exists() && bashFile.canExecute() -> bashFile.absolutePath
            shFile.exists() && shFile.canExecute() -> shFile.absolutePath
            loginFile.exists() && loginFile.canExecute() -> loginFile.absolutePath
            else -> "/system/bin/sh"
        }

    val interactiveShellPath: String
        get() = when (activeShellMode) {
            ShellMode.NATIVE_TERMUX -> when {
                loginFile.exists() && loginFile.canExecute() -> loginFile.absolutePath
                bashFile.exists() && bashFile.canExecute() -> bashFile.absolutePath
                shFile.exists() && shFile.canExecute() -> shFile.absolutePath
                else -> "/system/bin/sh"
            }
            ShellMode.PROOT -> prootBin.absolutePath
            ShellMode.ANDROID_SH -> "/system/bin/sh"
        }

    val commandShellPath: String
        get() = when (activeShellMode) {
            ShellMode.NATIVE_TERMUX -> nativeTermuxShellPath
            ShellMode.PROOT -> guestShellPath
            ShellMode.ANDROID_SH -> "/system/bin/sh"
        }

    /** Returns the native Termux `rg` (ripgrep) binary if installed and executable. */
    val nativeRipgrepBin: File?
        get() = File(binDir, "rg").takeIf { isNativeTermuxInstalled && it.isFile && it.canExecute() }

    /** Maps Android primary ABI to Termux/Alpine arch name (`aarch64`, `arm`, `x86_64`, `i686`). */
    val termuxArch: String
        get() {
            for (abi in Build.SUPPORTED_ABIS) {
                when (abi) {
                    "arm64-v8a" -> return "aarch64"
                    "armeabi-v7a" -> return "arm"
                    "x86_64" -> return "x86_64"
                    "x86" -> return "i686"
                }
            }
            return "aarch64"
        }

    val alpineArch: String
        get() = when (termuxArch) {
            "aarch64" -> "aarch64"
            "arm" -> "armv7"
            "x86_64" -> "x86_64"
            "i686" -> "x86"
            else -> "aarch64"
        }

    val ubuntuArch: String
        get() = when (termuxArch) {
            "aarch64" -> "arm64"
            "arm" -> "armhf"
            "x86_64" -> "amd64"
            else -> "arm64"
        }

    /** Maps a host path under [projectsDir] or [homeDir] to its guest path inside PRoot. */
    fun mapHostDirToGuest(hostDir: File?): String {
        if (hostDir == null) return "/workspace"
        val hostPath = runCatching { hostDir.canonicalPath }.getOrDefault(hostDir.absolutePath)
        val projPath = runCatching { projectsDir.canonicalPath }.getOrDefault(projectsDir.absolutePath)
        val homePath = runCatching { homeDir.canonicalPath }.getOrDefault(homeDir.absolutePath)
        return when {
            hostPath == projPath -> "/workspace"
            hostPath.startsWith("$projPath/") -> "/workspace/${hostPath.removePrefix("$projPath/")}"
            hostPath == homePath -> "/home/openmi"
            hostPath.startsWith("$homePath/") -> "/home/openmi/${hostPath.removePrefix("$homePath/")}"
            else -> "/workspace"
        }
    }

    /**
     * Maps a PRoot guest path (`/workspace/...`, `/home/openmi/...`, `/tmp/...`, or rootfs paths
     * like `/root/...`, `/etc/...`) back to its host [File]. Returns `null` if [guestPath] is not
     * an absolute guest path or is already an Android host path.
     */
    fun mapGuestPathToHost(guestPath: String, activeWorkspaceDir: File? = null): File? {
        val workspaceRoot = resolveWorkspaceBindHost(activeWorkspaceDir)
        return mapGuestPathToHost(
            guestPath = guestPath,
            filesDir = filesDir,
            projectsDir = workspaceRoot,
            homeDir = homeDir,
            tmpDir = tmpDir,
            rootfsDir = rootfsDir,
            isLinuxRootfsInstalled = isLinuxRootfsInstalled,
        )
    }

    private fun resolveWorkspaceBindHost(workspaceDir: File?): File {
        if (workspaceDir == null) return projectsDir
        val hostPath = runCatching { workspaceDir.canonicalPath }.getOrDefault(workspaceDir.absolutePath)
        val projPath = runCatching { projectsDir.canonicalPath }.getOrDefault(projectsDir.absolutePath)
        val homePath = runCatching { homeDir.canonicalPath }.getOrDefault(homeDir.absolutePath)
        val isUnderAppDirs = hostPath == projPath || hostPath.startsWith("$projPath/") ||
            hostPath == homePath || hostPath.startsWith("$homePath/")
        return if (isUnderAppDirs) projectsDir else workspaceDir
    }

    /**
     * Builds the PRoot argument list (excluding executable itself) to run a command or interactive
     * login shell inside [rootfsDir].
     */
    fun buildProotArgs(shellArgs: List<String>, workspaceDir: File? = null): List<String> {
        ensureBaseDirs()
        val workspaceBindHost = resolveWorkspaceBindHost(workspaceDir)
        val guestWorkDir = mapHostDirToGuest(workspaceDir)
        val args = mutableListOf(
            "--link2symlink",
            "-0",
            "-r", rootfsDir.absolutePath,
            "-b", "/dev",
            "-b", "/proc",
            "-b", "/sys",
            "-b", "${workspaceBindHost.absolutePath}:/workspace",
            "-b", "${homeDir.absolutePath}:/home/openmi",
            "-b", "${tmpDir.absolutePath}:/tmp",
            "-w", guestWorkDir,
            "/usr/bin/env", "-i",
            "HOME=/root",
            "USER=root",
            "TERM=xterm-256color",
            "COLORTERM=truecolor",
            "LANG=C.UTF-8",
            "PATH=/usr/local/sbin:/usr/local/bin:/usr/sbin:/usr/bin:/sbin:/bin",
            "TMPDIR=/tmp",
            "OPENMI_ANDROID=1",
            "OPENMI_WORKSPACE=/workspace",
            guestShellPath,
        )
        args.addAll(shellArgs)
        return args
    }

    /** Full argv (`[libproot.so, ...args]`) for [ProcessBuilder]. */
    fun buildProotProcessCommand(shellArgs: List<String>, workspaceDir: File? = null): List<String> =
        listOf(prootBin.absolutePath) + buildProotArgs(shellArgs, workspaceDir)

    /** Host environment variables required by PRoot itself. */
    fun buildProotEnvMap(): Map<String, String> {
        ensureBaseDirs()
        val env = LinkedHashMap<String, String>()
        env["PROOT_TMP_DIR"] = tmpDir.absolutePath
        if (prootLoaderBin.exists()) {
            env["PROOT_LOADER"] = prootLoaderBin.absolutePath
        }
        // Avoids seccomp/ptrace crashes on restricted Android vendor kernels
        env["PROOT_NO_SECCOMP"] = "1"
        env["TERM"] = "xterm-256color"
        env["COLORTERM"] = "truecolor"
        env["HOME"] = homeDir.absolutePath
        env["TMPDIR"] = tmpDir.absolutePath
        env["LD_LIBRARY_PATH"] = nativeLibDir.absolutePath
        return env
    }

    /** Environment variables for direct execution against the native Termux prefix (zero PRoot overhead). */
    fun buildNativeTermuxEnvMap(): Map<String, String> {
        ensureBaseDirs()
        prefixTmpDir.mkdirs()
        val env = LinkedHashMap<String, String>()
        env["TERM"] = "xterm-256color"
        env["COLORTERM"] = "truecolor"
        env["HOME"] = homeDir.absolutePath
        env["PREFIX"] = prefixDir.absolutePath
        env["TMPDIR"] = prefixTmpDir.absolutePath
        env["LANG"] = "en_US.UTF-8"
        env["SHELL"] = nativeTermuxShellPath
        env["PATH"] = binDir.absolutePath
        env["LD_LIBRARY_PATH"] = libDir.absolutePath
        env["TERMUX_VERSION"] = "openmi-1.0.0"
        env["TERMUX_APP_PACKAGE"] = appPackage
        env["OPENMI_ANDROID"] = "1"
        env["OPENMI_SHELL_MODE"] = "native_termux"
        env["OPENMI_WORKSPACE"] = projectsDir.absolutePath
        System.getenv("ANDROID_ROOT")?.let { env["ANDROID_ROOT"] = it }
        System.getenv("ANDROID_DATA")?.let { env["ANDROID_DATA"] = it }
        System.getenv("EXTERNAL_STORAGE")?.let { env["EXTERNAL_STORAGE"] = it }
        return env
    }

    fun buildEnvironmentMap(forceProot: Boolean = false): Map<String, String> = when (resolveShellMode(forceProot)) {
        ShellMode.NATIVE_TERMUX -> buildNativeTermuxEnvMap()
        ShellMode.PROOT -> buildProotEnvMap()
        ShellMode.ANDROID_SH -> {
            ensureBaseDirs()
            val env = LinkedHashMap<String, String>()
            val existingPath = System.getenv("PATH") ?: "/system/bin:/system/xbin"
            env["TERM"] = "xterm-256color"
            env["COLORTERM"] = "truecolor"
            env["HOME"] = homeDir.absolutePath
            env["TMPDIR"] = tmpDir.absolutePath
            env["LANG"] = "en_US.UTF-8"
            env["SHELL"] = "/system/bin/sh"
            env["PATH"] = existingPath
            env["OPENMI_ANDROID"] = "1"
            env["OPENMI_SHELL_MODE"] = "android_sh"
            env["OPENMI_WORKSPACE"] = projectsDir.absolutePath
            System.getenv("ANDROID_ROOT")?.let { env["ANDROID_ROOT"] = it }
            System.getenv("ANDROID_DATA")?.let { env["ANDROID_DATA"] = it }
            System.getenv("EXTERNAL_STORAGE")?.let { env["EXTERNAL_STORAGE"] = it }
            env
        }
    }

    fun buildEnvironmentArray(): Array<String> =
        buildEnvironmentMap().entries.map { "${it.key}=${it.value}" }.toTypedArray()

    companion object {
        fun mapGuestPathToHost(
            guestPath: String,
            filesDir: File,
            projectsDir: File,
            homeDir: File,
            tmpDir: File,
            rootfsDir: File,
            isLinuxRootfsInstalled: Boolean,
        ): File? {
            val p = guestPath.trim()
            if (!p.startsWith("/")) return null
            val filesPath = runCatching { filesDir.canonicalPath }.getOrDefault(filesDir.absolutePath)
            if (p == filesPath || p.startsWith("$filesPath/") ||
                p.startsWith("/data/") || p.startsWith("/storage/") || p.startsWith("/sdcard")
            ) {
                return null
            }
            return when {
                p == "/workspace" -> projectsDir
                p.startsWith("/workspace/") -> File(projectsDir, p.removePrefix("/workspace/"))
                p == "/home/openmi" -> homeDir
                p.startsWith("/home/openmi/") -> File(homeDir, p.removePrefix("/home/openmi/"))
                p == "/tmp" -> tmpDir
                p.startsWith("/tmp/") -> File(tmpDir, p.removePrefix("/tmp/"))
                isLinuxRootfsInstalled -> File(rootfsDir, p.removePrefix("/"))
                else -> null
            }
        }
    }
}
