package com.minetallest.openmi.termux

import android.content.Context
import android.os.Build
import java.io.File

/**
 * Canonical filesystem paths, PRoot command builders, and environment variables for
 * Openmi's on-device Linux runtime (official Alpine/Ubuntu rootfs via bundled `libproot.so`,
 * with fallback support for legacy Termux prefix or Android `/system/bin/sh`).
 */
class OpenmiPaths(context: Context) {
    val filesDir: File = context.filesDir
    val nativeLibDir: File = File(context.applicationInfo.nativeLibraryDir)

    // Bundled PRoot binaries extracted by Android from jniLibs/<abi>/
    val prootBin: File = File(nativeLibDir, "libproot.so")
    val prootLoaderBin: File = File(nativeLibDir, "libproot-loader.so")

    // On-device official Linux rootfs (Alpine / Ubuntu)
    val rootfsDir: File = File(filesDir, "rootfs")
    val stagingRootfsDir: File = File(filesDir, "rootfs-staging")
    val distroMarkerFile: File = File(rootfsDir, ".openmi_distro")

    // Legacy Termux prefix paths (kept for backwards compatibility)
    val prefixDir: File = File(filesDir, "usr")
    val stagingPrefixDir: File = File(filesDir, "usr-staging")
    val binDir: File = File(prefixDir, "bin")
    val libDir: File = File(prefixDir, "lib")
    val etcDir: File = File(prefixDir, "etc")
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
    }

    val hasProot: Boolean
        get() = prootBin.exists() && prootBin.canExecute()

    val isLinuxRootfsInstalled: Boolean
        get() = hasProot && (
            File(rootfsDir, "bin/sh").exists() ||
                File(rootfsDir, "usr/bin/sh").exists() ||
                File(rootfsDir, "bin/busybox").exists()
            )

    val isLegacyTermuxInstalled: Boolean
        get() = (bashFile.exists() && bashFile.canExecute()) || (shFile.exists() && shFile.canExecute())

    val isBootstrapInstalled: Boolean
        get() = isLinuxRootfsInstalled || isLegacyTermuxInstalled

    val installedDistroId: String
        get() = when {
            isLinuxRootfsInstalled -> runCatching { distroMarkerFile.readText().trim() }
                .getOrDefault("")
                .ifBlank { "linux" }
            isLegacyTermuxInstalled -> "termux"
            else -> ""
        }

    /** Shell path inside the Linux rootfs (prefers bash if installed, else /bin/sh). */
    val guestShellPath: String
        get() = when {
            File(rootfsDir, "bin/bash").exists() -> "/bin/bash"
            File(rootfsDir, "usr/bin/bash").exists() -> "/usr/bin/bash"
            else -> "/bin/sh"
        }

    val interactiveShellPath: String
        get() = when {
            isLinuxRootfsInstalled -> prootBin.absolutePath
            loginFile.exists() && loginFile.canExecute() -> loginFile.absolutePath
            bashFile.exists() && bashFile.canExecute() -> bashFile.absolutePath
            shFile.exists() && shFile.canExecute() -> shFile.absolutePath
            else -> "/system/bin/sh"
        }

    val commandShellPath: String
        get() = when {
            isLinuxRootfsInstalled -> guestShellPath
            bashFile.exists() && bashFile.canExecute() -> bashFile.absolutePath
            shFile.exists() && shFile.canExecute() -> shFile.absolutePath
            else -> "/system/bin/sh"
        }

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

    fun buildEnvironmentMap(): Map<String, String> {
        if (isLinuxRootfsInstalled) return buildProotEnvMap()
        ensureBaseDirs()
        val env = LinkedHashMap<String, String>()
        val existingPath = System.getenv("PATH") ?: "/system/bin:/system/xbin"
        env["TERM"] = "xterm-256color"
        env["COLORTERM"] = "truecolor"
        env["HOME"] = homeDir.absolutePath
        env["PREFIX"] = prefixDir.absolutePath
        env["TMPDIR"] = tmpDir.absolutePath
        env["LANG"] = "en_US.UTF-8"
        env["SHELL"] = commandShellPath
        env["PATH"] = "${binDir.absolutePath}:$existingPath"
        env["LD_LIBRARY_PATH"] = libDir.absolutePath
        env["TERMUX_VERSION"] = "openmi-1.0.0"
        env["TERMUX_APP_PACKAGE"] = "com.minetallest.openmi"
        env["OPENMI_ANDROID"] = "1"
        env["OPENMI_WORKSPACE"] = projectsDir.absolutePath
        System.getenv("ANDROID_ROOT")?.let { env["ANDROID_ROOT"] = it }
        System.getenv("ANDROID_DATA")?.let { env["ANDROID_DATA"] = it }
        System.getenv("EXTERNAL_STORAGE")?.let { env["EXTERNAL_STORAGE"] = it }
        return env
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
