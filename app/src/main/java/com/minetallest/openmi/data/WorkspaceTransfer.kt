package com.minetallest.openmi.data

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.provider.OpenableColumns
import android.webkit.MimeTypeMap
import androidx.core.content.FileProvider
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.BufferedInputStream
import java.io.BufferedOutputStream
import java.io.File
import java.util.zip.ZipEntry
import java.util.zip.ZipInputStream
import java.util.zip.ZipOutputStream

/**
 * Native Android Storage Access Framework (SAF) & FileProvider utilities
 * for importing files, sharing workspace files, and backing up / restoring workspaces as ZIPs.
 */
object WorkspaceTransfer {

    suspend fun importUrisIntoDir(
        context: Context,
        uris: List<Uri>,
        targetDir: File,
    ): List<File> = withContext(Dispatchers.IO) {
        targetDir.mkdirs()
        val imported = mutableListOf<File>()
        for (uri in uris) {
            runCatching {
                val rawName = queryDisplayName(context, uri)
                    ?: "imported_${System.currentTimeMillis()}"
                val safeName = rawName.replace(Regex("[/\\\\:*?\"<>|]"), "_")
                val dest = uniqueFile(targetDir, safeName)
                context.contentResolver.openInputStream(uri)?.use { input ->
                    dest.outputStream().use { out -> input.copyTo(out) }
                }
                if (dest.exists()) imported += dest
            }
        }
        imported
    }

    suspend fun exportDirToZip(
        context: Context,
        sourceDir: File,
        destUri: Uri,
    ): Int = withContext(Dispatchers.IO) {
        var count = 0
        val basePath = sourceDir.canonicalFile.toPath()
        context.contentResolver.openOutputStream(destUri)?.use { rawOut ->
            ZipOutputStream(BufferedOutputStream(rawOut)).use { zos ->
                sourceDir.walkTopDown()
                    .onEnter { it.name != ".git" && it.name != "node_modules" && it.name != "build" }
                    .filter { it.isFile && it.length() <= 64L * 1024L * 1024L }
                    .forEach { file ->
                        val rel = runCatching { basePath.relativize(file.canonicalFile.toPath()).toString() }
                            .getOrNull() ?: return@forEach
                        if (rel.startsWith(".git/") || rel.contains("/node_modules/") || rel.startsWith("node_modules/")) {
                            return@forEach
                        }
                        zos.putNextEntry(ZipEntry(rel.replace('\\', '/')))
                        file.inputStream().use { it.copyTo(zos) }
                        zos.closeEntry()
                        count++
                    }
            }
        }
        count
    }

    suspend fun restoreZipIntoDir(
        context: Context,
        zipUri: Uri,
        targetDir: File,
    ): Int = withContext(Dispatchers.IO) {
        targetDir.mkdirs()
        val canonicalTarget = targetDir.canonicalPath + File.separator
        var count = 0
        context.contentResolver.openInputStream(zipUri)?.use { rawIn ->
            ZipInputStream(BufferedInputStream(rawIn)).use { zis ->
                while (true) {
                    val entry = zis.nextEntry ?: break
                    val outFile = File(targetDir, entry.name)
                    val canonicalOut = outFile.canonicalPath
                    // Zip-slip guard
                    if (!canonicalOut.startsWith(canonicalTarget)) {
                        zis.closeEntry()
                        continue
                    }
                    if (entry.isDirectory) {
                        outFile.mkdirs()
                    } else {
                        outFile.parentFile?.mkdirs()
                        outFile.outputStream().use { out -> zis.copyTo(out) }
                        count++
                    }
                    zis.closeEntry()
                }
            }
        }
        count
    }

    fun buildShareFileIntent(context: Context, file: File): Intent {
        val uri = FileProvider.getUriForFile(
            context,
            "${context.packageName}.fileprovider",
            file,
        )
        val ext = file.extension.lowercase()
        val mime = MimeTypeMap.getSingleton().getMimeTypeFromExtension(ext) ?: "text/plain"
        val share = Intent(Intent.ACTION_SEND).apply {
            type = mime
            putExtra(Intent.EXTRA_STREAM, uri)
            putExtra(Intent.EXTRA_SUBJECT, file.name)
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        }
        return Intent.createChooser(share, "Share ${file.name}")
    }

    private fun queryDisplayName(context: Context, uri: Uri): String? {
        return runCatching {
            context.contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use { c ->
                if (c.moveToFirst()) c.getString(0) else null
            }
        }.getOrNull() ?: uri.lastPathSegment?.substringAfterLast('/')
    }

    private fun uniqueFile(dir: File, name: String): File {
        val candidate = File(dir, name)
        if (!candidate.exists()) return candidate
        val dot = name.lastIndexOf('.')
        val base = if (dot > 0) name.substring(0, dot) else name
        val ext = if (dot > 0) name.substring(dot) else ""
        var i = 1
        while (true) {
            val next = File(dir, "${base}_$i$ext")
            if (!next.exists()) return next
            i++
        }
    }
}
