package com.minetallest.openmi.termux

import android.content.Context
import android.os.Build
import java.io.File

/**
 * Canonical filesystem paths and environment variables for Openmi's embedded Termux runtime
 * built for package `com.minetallest.openmi`.
 */
class OpenmiPaths(context: Context) {
    val filesDir: File = context.filesDir
    val prefixDir: File = File(filesDir, "usr")
    val stagingPrefixDir: File = File(filesDir, "usr-staging")
    val binDir: File = File(prefixDir, "bin")
    val libDir: File = File(prefixDir, "lib")
    val etcDir: File = File(prefixDir, "etc")
    val tmpDir: File = File(prefixDir, "tmp")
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

    val isBootstrapInstalled: Boolean
        get() = (bashFile.exists() && bashFile.canExecute()) || (shFile.exists() && shFile.canExecute())

    val interactiveShellPath: String
        get() = when {
            loginFile.exists() && loginFile.canExecute() -> loginFile.absolutePath
            bashFile.exists() && bashFile.canExecute() -> bashFile.absolutePath
            shFile.exists() && shFile.canExecute() -> shFile.absolutePath
            else -> "/system/bin/sh"
        }

    val commandShellPath: String
        get() = when {
            bashFile.exists() && bashFile.canExecute() -> bashFile.absolutePath
            shFile.exists() && shFile.canExecute() -> shFile.absolutePath
            else -> "/system/bin/sh"
        }

    /** Maps Android primary ABI to Termux bootstrap arch name (`aarch64` or `arm`). */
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

    fun buildEnvironmentMap(): Map<String, String> {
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
}
