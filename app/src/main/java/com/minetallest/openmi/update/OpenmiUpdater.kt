package com.minetallest.openmi.update

import android.content.Context
import android.content.Intent
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.net.Uri
import android.os.Build
import android.provider.Settings
import androidx.core.content.FileProvider
import com.minetallest.openmi.BuildConfig
import com.minetallest.openmi.data.SafeHttpHeaders
import com.minetallest.openmi.data.safeHeader
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.withContext
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import okhttp3.ConnectionPool
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response
import java.io.File
import java.io.IOException
import java.security.MessageDigest
import java.util.concurrent.TimeUnit

@Serializable
data class GitHubReleaseAsset(
    val name: String = "",
    @SerialName("browser_download_url") val browserDownloadUrl: String = "",
    val size: Long = 0L,
    val digest: String? = null,
)

@Serializable
data class GitHubReleaseDto(
    @SerialName("tag_name") val tagName: String = "",
    val name: String = "",
    val body: String = "",
    @SerialName("html_url") val htmlUrl: String = "",
    @SerialName("published_at") val publishedAt: String = "",
    val prerelease: Boolean = false,
    val draft: Boolean = false,
    val assets: List<GitHubReleaseAsset> = emptyList(),
)

data class AppReleaseInfo(
    val versionTag: String,
    val title: String,
    val notes: String,
    val htmlUrl: String,
    val apkName: String,
    val apkUrl: String,
    val apkSizeBytes: Long,
    val sha256: String?,
    val publishedAt: String,
)

sealed interface UpdateState {
    data object Idle : UpdateState
    data object Checking : UpdateState
    data class UpToDate(val checkedVersion: String) : UpdateState
    data class Available(val release: AppReleaseInfo) : UpdateState
    data class Downloading(
        val release: AppReleaseInfo,
        val progress: Float,
        val downloadedBytes: Long,
        val totalBytes: Long,
    ) : UpdateState
    data class ReadyToInstall(val release: AppReleaseInfo, val apkFile: File) : UpdateState
    data class Error(val message: String) : UpdateState
}

/**
 * In-app GitHub Releases auto-updater for Openmi Android.
 * Supports automatic startup check, background Wi-Fi download, SHA-256 verification,
 * and native Android PackageInstaller handoff via FileProvider.
 */
class OpenmiUpdater(private val context: Context) {

    // Short keep-alive pool avoids stale Android sockets ("Software caused connection abort")
    // after carrier NAT drops or background/foreground transitions.
    private val connectionPool = ConnectionPool(2, 20, TimeUnit.SECONDS)

    private val http = OkHttpClient.Builder()
        .connectionPool(connectionPool)
        .connectTimeout(15, TimeUnit.SECONDS)
        .readTimeout(45, TimeUnit.SECONDS)
        .writeTimeout(15, TimeUnit.SECONDS)
        .retryOnConnectionFailure(true)
        .followRedirects(true)
        .build()

    // Used for `/releases/latest` so we read the lightweight 302 Location header directly
    // without fetching the heavy GitHub HTML release page (which often 503s under load).
    private val noRedirectHttp = http.newBuilder()
        .followRedirects(false)
        .followSslRedirects(false)
        .build()

    private val json = Json {
        ignoreUnknownKeys = true
        coerceInputValues = true
    }

    private val _state = MutableStateFlow<UpdateState>(UpdateState.Idle)
    val state: StateFlow<UpdateState> = _state.asStateFlow()

    val hasActionableUpdate: Boolean
        get() = _state.value is UpdateState.Available ||
            _state.value is UpdateState.ReadyToInstall ||
            _state.value is UpdateState.Downloading

    private val updatesDir: File
        get() = File(context.cacheDir, "updates").apply { mkdirs() }

    suspend fun checkForUpdates(
        autoDownloadOnWifi: Boolean = false,
        silent: Boolean = false,
    ): AppReleaseInfo? = withContext(Dispatchers.IO) {
        val currentState = _state.value
        if (currentState is UpdateState.Downloading) return@withContext currentState.release
        if (!silent) _state.value = UpdateState.Checking

        runCatching {
            val info = try {
                fetchLatestReleaseViaApi()
            } catch (apiErr: Throwable) {
                // Unauthenticated GitHub API can be rate-limited (HTTP 403/429) or transiently
                // unavailable (502/503/504 / connection abort). Fall back to lightweight web paths.
                try {
                    fetchLatestReleaseViaWeb()
                } catch (webErr: Throwable) {
                    throw IllegalStateException(formatFriendlyUpdateError(apiErr, webErr))
                }
            }

            if (info == null) {
                if (!silent) _state.value = UpdateState.UpToDate(BuildConfig.VERSION_NAME)
                return@runCatching null
            }

            if (!isNewerVersion(info.versionTag, BuildConfig.VERSION_NAME)) {
                if (!silent) _state.value = UpdateState.UpToDate(BuildConfig.VERSION_NAME)
                return@runCatching null
            }

            // If already downloaded & verified on disk, jump straight to ReadyToInstall
            val cachedApk = apkFileFor(info)
            if (cachedApk.exists() && cachedApk.length() > 100_000L && verifySha256(cachedApk, info.sha256)) {
                _state.value = UpdateState.ReadyToInstall(info, cachedApk)
                return@runCatching info
            }

            _state.value = UpdateState.Available(info)
            if (autoDownloadOnWifi && isOnUnmeteredWifi()) {
                downloadRelease(info)
            }
            info
        }.getOrElse { err ->
            if (!silent) {
                _state.value = UpdateState.Error(err.message ?: "Update check failed")
            }
            null
        }
    }

    private suspend fun <T> executeWithRetry(
        client: OkHttpClient = http,
        request: Request,
        maxAttempts: Int = 3,
        handle: (Response) -> T,
    ): T {
        var lastError: Throwable? = null
        for (attempt in 1..maxAttempts) {
            try {
                client.newCall(request).execute().use { resp ->
                    if (isRetryableHttpStatus(resp.code) && attempt < maxAttempts) {
                        lastError = IllegalStateException("HTTP ${resp.code}")
                    } else {
                        return handle(resp)
                    }
                }
            } catch (err: IOException) {
                // Evict stale/aborted sockets (e.g. "Software caused connection abort") before retrying.
                connectionPool.evictAll()
                lastError = err
                if (attempt >= maxAttempts) throw err
            }
            delay(500L * attempt * attempt)
        }
        throw lastError ?: IllegalStateException("Request failed after $maxAttempts attempts")
    }

    private suspend fun fetchLatestReleaseViaApi(): AppReleaseInfo? {
        val url = "https://api.github.com/repos/${BuildConfig.GITHUB_REPO}/releases/latest"
        val req = Request.Builder()
            .url(url)
            .safeHeader(SafeHttpHeaders.ACCEPT, "application/vnd.github+json")
            .safeHeader(SafeHttpHeaders.USER_AGENT, userAgent())
            .build()

        val dto = executeWithRetry(http, req) { resp ->
            if (!resp.isSuccessful) {
                throw IllegalStateException("GitHub API ${resp.code}")
            }
            val body = resp.body.string()
            json.decodeFromString(GitHubReleaseDto.serializer(), body)
        }

        if (dto.draft || dto.tagName.isBlank()) return null

        val asset = pickReleaseApk(dto.assets)
            ?: throw IllegalStateException("Release ${dto.tagName} has no APK asset")

        if (!asset.browserDownloadUrl.startsWith("https://", ignoreCase = true)) {
            throw IllegalStateException("Refusing non-HTTPS APK download URL")
        }

        val expectedSha = resolveExpectedSha256(asset, dto)
            ?: throw IllegalStateException("Release ${dto.tagName} is missing a SHA-256 digest; refusing unverified update")

        return AppReleaseInfo(
            versionTag = dto.tagName,
            title = dto.name.ifBlank { "Openmi ${dto.tagName}" },
            notes = dto.body.trim(),
            htmlUrl = dto.htmlUrl.ifBlank { "https://github.com/${BuildConfig.GITHUB_REPO}/releases/tag/${dto.tagName}" },
            apkName = asset.name,
            apkUrl = asset.browserDownloadUrl,
            apkSizeBytes = asset.size,
            sha256 = expectedSha,
            publishedAt = dto.publishedAt,
        )
    }

    private suspend fun fetchLatestReleaseViaWeb(): AppReleaseInfo? {
        val repo = BuildConfig.GITHUB_REPO
        val tag = resolveLatestTagViaRedirect(repo)
            ?: resolveLatestTagViaAtom(repo)
            ?: throw IllegalStateException("GitHub releases temporarily unavailable")

        val encodedTag = Uri.encode(tag)
        val base = "https://github.com/$repo/releases/download/$encodedTag"
        val candidates = listOf("openmi-android.apk", "app-release.apk")

        val sums = fetchTextOrNull("$base/SHA256SUMS.txt")
        var apkName: String? = null
        var sha: String? = null

        for (candidate in candidates) {
            val fromSums = extractSha256ForFile(sums, candidate)
            if (fromSums != null) {
                apkName = candidate
                sha = fromSums
                break
            }
            val fromSidecar = extractSha256FromText(
                fetchTextOrNull("$base/$candidate.sha256"),
                candidate,
            )
            if (fromSidecar != null) {
                apkName = candidate
                sha = fromSidecar
                break
            }
        }

        if (apkName == null || sha == null) {
            // Last resort: read the release page body for an explicit `sha256:<hex>` digest.
            val html = fetchTextOrNull("https://github.com/$repo/releases/tag/$encodedTag")
            val fromBody = extractSha256FromReleaseBody(html)
            if (fromBody != null) {
                apkName = candidates.first()
                sha = fromBody
            }
        }

        val resolvedApkName = apkName
            ?: throw IllegalStateException("Release $tag is missing a SHA-256 digest; refusing unverified update")
        val resolvedSha = sha
            ?: throw IllegalStateException("Release $tag is missing a SHA-256 digest; refusing unverified update")

        return AppReleaseInfo(
            versionTag = tag,
            title = "Openmi $tag",
            notes = "",
            htmlUrl = "https://github.com/$repo/releases/tag/$encodedTag",
            apkName = resolvedApkName,
            apkUrl = "$base/$resolvedApkName",
            apkSizeBytes = 0L,
            sha256 = resolvedSha,
            publishedAt = "",
        )
    }

    private suspend fun resolveLatestTagViaRedirect(repo: String): String? {
        val latestUrl = "https://github.com/$repo/releases/latest"
        // Requesting JSON without following redirects returns a lightweight 302 with the
        // target tag in `Location`, avoiding GitHub's heavy HTML release page (frequent 503).
        val req = Request.Builder()
            .url(latestUrl)
            .safeHeader(SafeHttpHeaders.ACCEPT, "application/json")
            .safeHeader(SafeHttpHeaders.USER_AGENT, userAgent())
            .build()

        return runCatching {
            executeWithRetry(noRedirectHttp, req, maxAttempts = 2) { resp ->
                if (resp.code in 300..399) {
                    val location = resp.header("Location").orEmpty()
                    parseTagFromReleaseUrl(location)
                        ?: throw IllegalStateException("Unexpected redirect: $location")
                } else if (resp.isSuccessful) {
                    parseTagFromReleaseUrl(resp.request.url.toString())
                        ?: runCatching {
                            json.decodeFromString(GitHubReleaseDto.serializer(), resp.body.string())
                                .tagName
                                .takeIf { it.isNotBlank() }
                        }.getOrNull()
                } else {
                    throw IllegalStateException("GitHub releases ${resp.code}")
                }
            }
        }.getOrNull()
    }

    private suspend fun resolveLatestTagViaAtom(repo: String): String? {
        val feed = fetchTextOrNull("https://github.com/$repo/releases.atom") ?: return null
        return parseLatestTagFromAtom(feed)
    }

    private suspend fun fetchTextOrNull(url: String): String? {
        val req = Request.Builder()
            .url(url)
            .safeHeader(SafeHttpHeaders.USER_AGENT, userAgent())
            .build()
        return runCatching {
            executeWithRetry(http, req, maxAttempts = 2) { resp ->
                if (!resp.isSuccessful) null else resp.body.string()
            }
        }.getOrNull()
    }

    private fun userAgent() = "Openmi-Android/${BuildConfig.VERSION_NAME}"

    suspend fun downloadRelease(release: AppReleaseInfo): Result<File> = withContext(Dispatchers.IO) {
        runCatching {
            if (!release.apkUrl.startsWith("https://", ignoreCase = true)) {
                throw IllegalStateException("Refusing non-HTTPS APK download URL")
            }
            val expectedSha = normalizeSha256Hex(release.sha256)
                ?: throw IllegalStateException("Release ${release.versionTag} is missing a SHA-256 digest; refusing unverified update")

            val target = apkFileFor(release)
            if (target.exists() && target.length() > 100_000L && verifySha256(target, expectedSha)) {
                _state.value = UpdateState.ReadyToInstall(release, target)
                return@runCatching target
            }

            // Clean older cached APKs to save storage
            updatesDir.listFiles()?.forEach { f ->
                if (f.name != target.name) runCatching { f.delete() }
            }

            val tmp = File(updatesDir, "${target.name}.part")
            _state.value = UpdateState.Downloading(release, 0f, 0L, release.apkSizeBytes)

            var lastDownloadErr: Throwable? = null
            var downloadedOk = false
            for (attempt in 1..3) {
                try {
                    val existingBytes = if (tmp.exists() && tmp.length() > 0L) tmp.length() else 0L
                    val reqBuilder = Request.Builder()
                        .url(release.apkUrl)
                        .safeHeader(SafeHttpHeaders.USER_AGENT, userAgent())
                    if (existingBytes > 0L) {
                        reqBuilder.header("Range", "bytes=$existingBytes-")
                    }

                    http.newCall(reqBuilder.build()).execute().use { resp ->
                        if (isRetryableHttpStatus(resp.code) && attempt < 3) {
                            throw IOException("Download server temporarily unavailable (HTTP ${resp.code})")
                        }
                        if (!resp.isSuccessful && resp.code != 416) {
                            throw IllegalStateException("Download failed (HTTP ${resp.code})")
                        }
                        if (resp.code == 416) {
                            // Range not satisfiable: discard partial file and retry from scratch.
                            tmp.delete()
                            if (attempt < 3) throw IOException("Resetting partial download")
                            throw IllegalStateException("Download failed (HTTP 416)")
                        }

                        val resumed = resp.code == 206 && existingBytes > 0L
                        val body = resp.body
                        val contentLen = body.contentLength()
                        val total = when {
                            resumed && contentLen > 0L -> existingBytes + contentLen
                            contentLen > 0L -> contentLen
                            else -> release.apkSizeBytes
                        }
                        var downloaded = if (resumed) existingBytes else 0L
                        var lastEmit = 0L

                        body.byteStream().use { input ->
                            java.io.FileOutputStream(tmp, resumed).use { out ->
                                val buf = ByteArray(16 * 1024)
                                while (true) {
                                    val read = input.read(buf)
                                    if (read <= 0) break
                                    out.write(buf, 0, read)
                                    downloaded += read
                                    val now = System.currentTimeMillis()
                                    if (now - lastEmit >= 120L || (total > 0 && downloaded >= total)) {
                                        lastEmit = now
                                        val prog = if (total > 0L) (downloaded.toFloat() / total.toFloat()).coerceIn(0f, 1f) else 0f
                                        _state.value = UpdateState.Downloading(release, prog, downloaded, total)
                                    }
                                }
                            }
                        }
                    }
                    downloadedOk = true
                    break
                } catch (err: IOException) {
                    connectionPool.evictAll()
                    lastDownloadErr = err
                    if (attempt >= 3) throw err
                    delay(750L * attempt)
                }
            }
            if (!downloadedOk) {
                throw lastDownloadErr ?: IllegalStateException("APK download failed")
            }

            if (!verifySha256(tmp, expectedSha)) {
                tmp.delete()
                throw IllegalStateException("Downloaded APK failed SHA-256 integrity check")
            }

            if (target.exists()) target.delete()
            if (!tmp.renameTo(target)) {
                tmp.copyTo(target, overwrite = true)
                tmp.delete()
            }

            _state.value = UpdateState.ReadyToInstall(release, target)
            target
        }.onFailure { err ->
            _state.value = UpdateState.Error(err.message ?: "APK download failed")
        }
    }

    fun canRequestPackageInstalls(): Boolean {
        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            context.packageManager.canRequestPackageInstalls()
        } else {
            true
        }
    }

    fun buildUnknownSourcesSettingsIntent(): Intent {
        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            Intent(
                Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES,
                Uri.parse("package:${context.packageName}"),
            ).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        } else {
            Intent(Settings.ACTION_SECURITY_SETTINGS).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }
    }

    fun buildInstallIntent(apkFile: File): Intent {
        val uri = FileProvider.getUriForFile(
            context,
            "${context.packageName}.fileprovider",
            apkFile,
        )
        return Intent(Intent.ACTION_VIEW).apply {
            setDataAndType(uri, "application/vnd.android.package-archive")
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        }
    }

    private fun apkFileFor(release: AppReleaseInfo): File {
        val safeTag = release.versionTag.replace(Regex("[^A-Za-z0-9._-]"), "_")
        return File(updatesDir, "openmi-$safeTag.apk")
    }

    private fun isOnUnmeteredWifi(): Boolean {
        return runCatching {
            val cm = context.getSystemService(Context.CONNECTIVITY_SERVICE) as? ConnectivityManager ?: return false
            val net = cm.activeNetwork ?: return false
            val caps = cm.getNetworkCapabilities(net) ?: return false
            caps.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) &&
                caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_NOT_METERED)
        }.getOrDefault(false)
    }

    private suspend fun resolveExpectedSha256(asset: GitHubReleaseAsset, release: GitHubReleaseDto): String? {
        // 1. Native GitHub Releases API digest field (`sha256:<64-hex>`)
        normalizeSha256Hex(asset.digest)?.let { return it }

        // 2. Companion checksum asset (e.g., `app-release.apk.sha256` or `SHA256SUMS`)
        val shaAsset = release.assets.firstOrNull { candidate ->
            val n = candidate.name.lowercase()
            candidate.browserDownloadUrl.startsWith("https://", ignoreCase = true) &&
                (n == "${asset.name.lowercase()}.sha256" || n.endsWith(".sha256") || n == "sha256sums" || n == "sha256sums.txt")
        }
        if (shaAsset != null) {
            val fetched = fetchTextOrNull(shaAsset.browserDownloadUrl)
            extractSha256FromText(fetched, asset.name)?.let { return it }
        }

        // 3. Explicit `sha256:<64-hex>` digest published in the release body
        return extractSha256FromReleaseBody(release.body)
    }

    private fun verifySha256(file: File, expectedHex: String?): Boolean {
        val normalized = normalizeSha256Hex(expectedHex) ?: return false
        val digest = MessageDigest.getInstance("SHA-256")
        file.inputStream().use { input ->
            val buf = ByteArray(16 * 1024)
            while (true) {
                val n = input.read(buf)
                if (n <= 0) break
                digest.update(buf, 0, n)
            }
        }
        val actual = digest.digest().joinToString("") { "%02x".format(it) }
        return actual.equals(normalized, ignoreCase = true)
    }

    companion object {
        private val SHA256_HEX_REGEX = Regex("^[0-9a-fA-F]{64}$")
        private val BODY_SHA256_REGEX = Regex("sha256:([0-9a-fA-F]{64})", RegexOption.IGNORE_CASE)
        private val SUMFILE_LINE_REGEX = Regex("^([0-9a-fA-F]{64})(?:\\s+\\*?(.+))?$")
        private val ATOM_RELEASE_HREF_REGEX = Regex("""href=["']([^"']*/releases/tag/[^"']+)["']""", RegexOption.IGNORE_CASE)

        internal fun isRetryableHttpStatus(code: Int): Boolean =
            code == 408 || code == 429 || code in 500..599

        internal fun parseLatestTagFromAtom(xml: String?): String? {
            if (xml.isNullOrBlank()) return null
            val tags = ATOM_RELEASE_HREF_REGEX.findAll(xml)
                .mapNotNull { m -> parseTagFromReleaseUrl(m.groupValues[1]) }
                .distinct()
                .toList()
            if (tags.isEmpty()) return null
            return tags.firstOrNull { !it.contains('-') } ?: tags.first()
        }

        internal fun formatFriendlyUpdateError(apiErr: Throwable, webErr: Throwable): String {
            val combined = "${apiErr.message.orEmpty()} ${webErr.message.orEmpty()}"
            return when {
                combined.contains("503") || combined.contains("504") || combined.contains("502") ||
                    combined.contains("temporarily unavailable", ignoreCase = true) ->
                    "GitHub Releases is temporarily unavailable. Please try again in a moment."
                combined.contains("connection abort", ignoreCase = true) ||
                    combined.contains("timeout", ignoreCase = true) ||
                    combined.contains("reset", ignoreCase = true) ||
                    combined.contains("Unable to resolve host", ignoreCase = true) ->
                    "Network connection was interrupted while checking for updates. Please try again."
                else ->
                    "${apiErr.message ?: "GitHub API failed"}; fallback: ${webErr.message ?: "web release check failed"}"
            }
        }

        internal fun normalizeSha256Hex(raw: String?): String? {
            val clean = raw?.trim()?.removePrefix("sha256:")?.removePrefix("SHA256:")?.trim() ?: return null
            return clean.lowercase().takeIf { SHA256_HEX_REGEX.matches(it) }
        }

        internal fun extractSha256FromReleaseBody(body: String?): String? {
            if (body.isNullOrBlank()) return null
            val match = BODY_SHA256_REGEX.find(body) ?: return null
            return normalizeSha256Hex(match.groupValues[1])
        }

        internal fun extractSha256ForFile(text: String?, apkName: String): String? {
            if (text.isNullOrBlank()) return null
            for (rawLine in text.lineSequence()) {
                val line = rawLine.trim()
                if (line.isEmpty() || line.startsWith("#")) continue
                val m = SUMFILE_LINE_REGEX.matchEntire(line) ?: continue
                val fileRef = m.groupValues[2].trim().substringAfterLast('/')
                if (fileRef.equals(apkName, ignoreCase = true)) return m.groupValues[1].lowercase()
            }
            return null
        }

        internal fun parseTagFromReleaseUrl(url: String): String? {
            val marker = "/releases/tag/"
            val idx = url.indexOf(marker, ignoreCase = true)
            if (idx < 0) return null
            val raw = url.substring(idx + marker.length)
                .substringBefore('?')
                .substringBefore('#')
                .trimEnd('/')
            if (raw.isBlank()) return null
            return runCatching { java.net.URLDecoder.decode(raw, "UTF-8") }.getOrNull()
                ?.takeIf { it.isNotBlank() }
        }

        internal fun extractSha256FromText(text: String?, apkName: String): String? {
            if (text.isNullOrBlank()) return null
            var fallback: String? = null
            for (rawLine in text.lineSequence()) {
                val line = rawLine.trim()
                if (line.isEmpty() || line.startsWith("#")) continue
                val m = SUMFILE_LINE_REGEX.matchEntire(line) ?: continue
                val hex = m.groupValues[1].lowercase()
                val fileRef = m.groupValues[2].trim().substringAfterLast('/')
                if (fileRef.equals(apkName, ignoreCase = true)) return hex
                if (fallback == null) fallback = hex
            }
            return fallback
        }

        /** Compares semantic versions like "v1.2.0" vs "1.1.0". Returns true if remote > current. */
        fun isNewerVersion(remoteTag: String, currentVersion: String): Boolean {
            val r = parseSemver(remoteTag)
            val c = parseSemver(currentVersion)
            for (i in 0 until maxOf(r.size, c.size)) {
                val rv = r.getOrElse(i) { 0 }
                val cv = c.getOrElse(i) { 0 }
                if (rv != cv) return rv > cv
            }
            return false
        }

        private fun parseSemver(raw: String): List<Int> {
            return raw.trim()
                .removePrefix("v")
                .removePrefix("V")
                .substringBefore('-')
                .substringBefore('+')
                .split('.')
                .mapNotNull { it.toIntOrNull() }
        }

        fun pickReleaseApk(assets: List<GitHubReleaseAsset>): GitHubReleaseAsset? {
            val apks = assets.filter { it.name.endsWith(".apk", ignoreCase = true) && it.browserDownloadUrl.isNotBlank() }
            if (apks.isEmpty()) return null
            return apks.firstOrNull { it.name.equals("app-release.apk", ignoreCase = true) }
                ?: apks.firstOrNull { !it.name.contains("debug", ignoreCase = true) }
                ?: apks.first()
        }
    }
}
