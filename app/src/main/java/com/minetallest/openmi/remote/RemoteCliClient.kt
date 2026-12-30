package com.minetallest.openmi.remote

import android.net.Uri
import android.util.Base64
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.isActive
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.doubleOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.longOrNull
import kotlinx.serialization.json.put
import okhttp3.Call
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import okhttp3.WebSocket
import okhttp3.WebSocketListener
import java.io.BufferedReader
import java.io.InputStreamReader
import java.net.URLEncoder
import java.util.concurrent.TimeUnit

/**
 * Direct peer-to-peer HTTP + SSE + WebSocket client for an Openmi CLI background server.
 * Talks directly to the paired PC over LAN, Tailscale, custom HTTPS URL, or OpenTunnel
 * with zero Supabase traffic or quota usage.
 */
class RemoteCliClient {

    private val json = Json {
        ignoreUnknownKeys = true
        isLenient = true
    }

    private val http: OkHttpClient = OkHttpClient.Builder()
        .connectTimeout(12, TimeUnit.SECONDS)
        .readTimeout(30, TimeUnit.SECONDS)
        .writeTimeout(30, TimeUnit.SECONDS)
        .retryOnConnectionFailure(true)
        .build()

    private val streamHttp: OkHttpClient = OkHttpClient.Builder()
        .connectTimeout(15, TimeUnit.SECONDS)
        .readTimeout(0, TimeUnit.SECONDS) // infinite SSE/WS read timeout
        .writeTimeout(30, TimeUnit.SECONDS)
        .pingInterval(25, TimeUnit.SECONDS)
        .retryOnConnectionFailure(true)
        .build()

    private fun basicAuthHeader(token: String): String {
        val raw = "openmi:$token".toByteArray(Charsets.UTF_8)
        return "Basic " + Base64.encodeToString(raw, Base64.NO_WRAP)
    }

    private fun normalizeBaseUrl(raw: String): String {
        val trimmed = raw.trim().trimEnd('/')
        if (trimmed.isEmpty()) return ""
        val withScheme = if (trimmed.contains("://")) {
            trimmed
        } else {
            val host = trimmed.substringBefore('/').substringBefore(':')
            val isPrivate = host == "localhost" ||
                host == "127.0.0.1" ||
                host.startsWith("192.168.") ||
                host.startsWith("10.") ||
                host.startsWith("100.") ||
                host.matches(Regex("^172\\.(1[6-9]|2[0-9]|3[0-1])\\..*"))
            if (isPrivate) "http://$trimmed" else "https://$trimmed"
        }
        return withScheme.trimEnd('/')
    }

    private fun encodeQuery(value: String): String = URLEncoder.encode(value, "UTF-8")

    private fun locationQuery(directory: String?): String {
        val clean = directory?.trim().orEmpty()
        if (clean.isEmpty()) return ""
        return "location%5Bdirectory%5D=${encodeQuery(clean)}"
    }

    private fun appendQuery(url: String, vararg pairs: Pair<String, String?>): String {
        val parts = pairs.mapNotNull { (k, v) ->
            val clean = v?.trim().orEmpty()
            if (clean.isEmpty()) null else "$k=${encodeQuery(clean)}"
        }
        if (parts.isEmpty()) return url
        val sep = if (url.contains('?')) '&' else '?'
        return url + sep + parts.joinToString("&")
    }

    private fun buildRequest(
        baseUrl: String,
        pathAndQuery: String,
        token: String?,
        method: String = "GET",
        bodyJson: String? = null,
        rawBytes: ByteArray? = null,
        rawContentType: String = "application/octet-stream",
        extraHeaders: Map<String, String> = emptyMap(),
    ): Request {
        val url = normalizeBaseUrl(baseUrl) + pathAndQuery
        val builder = Request.Builder()
            .url(url)
            .header("Accept", "application/json")
        if (!token.isNullOrBlank()) {
            builder.header("Authorization", basicAuthHeader(token))
        }
        extraHeaders.forEach { (k, v) -> builder.header(k, v) }
        when (method.uppercase()) {
            "GET" -> builder.get()
            "DELETE" -> {
                if (bodyJson != null) {
                    builder.delete(bodyJson.toRequestBody(JSON_MEDIA))
                } else {
                    builder.delete()
                }
            }
            "POST" -> {
                val body = when {
                    rawBytes != null -> rawBytes.toRequestBody(rawContentType.toMediaType())
                    bodyJson != null -> bodyJson.toRequestBody(JSON_MEDIA)
                    else -> ByteArray(0).toRequestBody(null)
                }
                builder.post(body)
            }
            "PUT" -> {
                val body = (bodyJson ?: "{}").toRequestBody(JSON_MEDIA)
                builder.put(body)
            }
            "PATCH" -> {
                val body = (bodyJson ?: "{}").toRequestBody(JSON_MEDIA)
                builder.patch(body)
            }
        }
        return builder.build()
    }

    private suspend fun executeJson(request: Request): JsonElement = withContext(Dispatchers.IO) {
        http.newCall(request).execute().use { resp ->
            val text = resp.body.string()
            if (!resp.isSuccessful) {
                val msg = runCatching {
                    json.parseToJsonElement(text).jsonObject["message"]?.jsonPrimitive?.contentOrNull
                }.getOrNull()
                throw RemoteCliException(
                    statusCode = resp.code,
                    message = msg?.takeIf { it.isNotBlank() } ?: "HTTP ${resp.code}: ${text.take(240).ifBlank { resp.message }}",
                )
            }
            if (text.isBlank()) JsonNull else json.parseToJsonElement(text)
        }
    }

    private suspend fun executeNoContent(request: Request) = withContext(Dispatchers.IO) {
        http.newCall(request).execute().use { resp ->
            if (!resp.isSuccessful) {
                val text = resp.body.string()
                val msg = runCatching {
                    json.parseToJsonElement(text).jsonObject["message"]?.jsonPrimitive?.contentOrNull
                }.getOrNull()
                throw RemoteCliException(
                    statusCode = resp.code,
                    message = msg?.takeIf { it.isNotBlank() } ?: "HTTP ${resp.code}: ${text.take(240).ifBlank { resp.message }}",
                )
            }
        }
    }

    // ==================== Pairing & Connection ====================

    /**
     * Parses any pairing input:
     * 1) CLI / TUI QR JSON payload: `{"code":"...","urls":["https://..."],"name":"..."}`
     * 2) Direct pairing link: `https://host/auth/connect/<code>` or `https://host/#pair=<code>`
     * 3) Deep link: `openmi://pair?url=...&code=...`
     * 4) Plain server URL (when combined with manual code or password)
     */
    fun parsePairingInput(rawInput: String): ParsedPairingInput? {
        val trimmed = rawInput.trim()
        if (trimmed.isEmpty()) return null

        // Case 1: JSON QR payload from `openmi pair` or TUI `/pair`
        if (trimmed.startsWith("{")) {
            val parsed = runCatching { json.parseToJsonElement(trimmed).jsonObject }.getOrNull()
            if (parsed != null) {
                val code = parsed["code"]?.jsonPrimitive?.contentOrNull?.trim()?.takeIf { it.isNotEmpty() }
                val password = parsed["password"]?.jsonPrimitive?.contentOrNull?.trim()?.takeIf { it.isNotEmpty() }
                val name = parsed["name"]?.jsonPrimitive?.contentOrNull?.trim()?.takeIf { it.isNotEmpty() }
                val deviceId = parsed["deviceId"]?.jsonPrimitive?.contentOrNull?.trim()?.takeIf { it.isNotEmpty() }
                val urls = buildList {
                    parsed["urls"]?.jsonArray?.forEach { el ->
                        el.jsonPrimitive.contentOrNull?.let { normalizeBaseUrl(it) }?.takeIf { it.isNotEmpty() }?.let(::add)
                    }
                    parsed["url"]?.jsonPrimitive?.contentOrNull?.let { normalizeBaseUrl(it) }?.takeIf { it.isNotEmpty() }?.let(::add)
                }.distinct()
                if (urls.isNotEmpty()) {
                    return ParsedPairingInput(urls = urls, code = code, password = password, suggestedName = name, deviceId = deviceId)
                }
            }
        }

        // Case 2: openmi://pair?url=...&code=...
        if (trimmed.startsWith("openmi://", ignoreCase = true)) {
            val uri = runCatching { Uri.parse(trimmed) }.getOrNull() ?: return null
            val urlParam = uri.getQueryParameter("url")?.let(::normalizeBaseUrl)?.takeIf { it.isNotEmpty() }
            val urlsParam = uri.getQueryParameters("urls").map(::normalizeBaseUrl).filter { it.isNotEmpty() }
            val code = uri.getQueryParameter("code")?.trim()?.takeIf { it.isNotEmpty() }
            val password = uri.getQueryParameter("password")?.trim()?.takeIf { it.isNotEmpty() }
            val name = uri.getQueryParameter("name")?.trim()?.takeIf { it.isNotEmpty() }
            val deviceId = uri.getQueryParameter("deviceId")?.trim()?.takeIf { it.isNotEmpty() }
            val allUrls = (listOfNotNull(urlParam) + urlsParam).distinct()
            if (allUrls.isNotEmpty()) {
                return ParsedPairingInput(urls = allUrls, code = code, password = password, suggestedName = name, deviceId = deviceId)
            }
            return null
        }

        // Case 3: Direct HTTP(S) link with `/auth/connect/<code>` or `#pair=<code>`
        val candidateUrl = normalizeBaseUrl(trimmed)
        val uri = runCatching { Uri.parse(candidateUrl) }.getOrNull() ?: return null
        val scheme = uri.scheme?.lowercase()
        val host = uri.host
        if ((scheme == "http" || scheme == "https") && !host.isNullOrBlank()) {
            val portPart = if (uri.port > 0) ":${uri.port}" else ""
            val origin = "$scheme://$host$portPart"
            val path = uri.encodedPath.orEmpty()
            val connectMatch = Regex("^/auth/connect/([^/]+)$").find(path)
            if (connectMatch != null) {
                val code = Uri.decode(connectMatch.groupValues[1])
                return ParsedPairingInput(urls = listOf(origin), code = code)
            }
            val fragment = uri.fragment.orEmpty()
            val fragMatch = Regex("(?:^|&)pair=([^&]+)").find(fragment)
            if (fragMatch != null) {
                val code = Uri.decode(fragMatch.groupValues[1])
                return ParsedPairingInput(urls = listOf(origin), code = code)
            }
            return ParsedPairingInput(urls = listOf(candidateUrl))
        }

        return null
    }

    /**
     * Redeems a one-time pairing code against candidate URLs (trying in priority order),
     * then queries `/api/info` to retrieve hostname, version, and all reachable URLs.
     */
    suspend fun pairWithCode(
        candidateUrls: List<String>,
        code: String,
    ): Pair<String, Pair<String, RemoteServerInfo>> {
        val urls = candidateUrls.map(::normalizeBaseUrl).filter { it.isNotEmpty() }.distinct()
        require(urls.isNotEmpty()) { "No server URL provided" }
        var lastError: Throwable? = null
        for (url in urls) {
            try {
                val req = buildRequest(
                    baseUrl = url,
                    pathAndQuery = "/auth/connect/${encodeQuery(code.trim())}",
                    token = null,
                    method = "GET",
                )
                val obj = executeJson(req).jsonObject
                val token = obj["token"]?.jsonPrimitive?.contentOrNull?.takeIf { it.isNotBlank() }
                    ?: error("Server did not return a session token")
                val info = getServerInfo(url, token)
                return url to (token to info)
            } catch (e: Throwable) {
                lastError = e
                // If the server explicitly rejected the code (401/403), don't mask that error with unreachable errors.
                if (e is RemoteCliException && (e.statusCode == 401 || e.statusCode == 403)) {
                    throw e
                }
            }
        }
        throw lastError ?: IllegalStateException("Could not reach Openmi CLI server")
    }

    /**
     * Resolves the first reachable URL for an already-paired computer and fetches its [RemoteServerInfo].
     */
    suspend fun connectExisting(computer: PairedComputer): Pair<String, RemoteServerInfo> {
        val candidates = (listOf(computer.activeUrl) + computer.urls)
            .map(::normalizeBaseUrl)
            .filter { it.isNotEmpty() }
            .distinct()
        var lastError: Throwable? = null
        for (url in candidates) {
            try {
                val info = getServerInfo(url, computer.sessionToken)
                return url to info
            } catch (e: Throwable) {
                lastError = e
                if (e is RemoteCliException && (e.statusCode == 401 || e.statusCode == 403)) {
                    throw e
                }
            }
        }
        throw lastError ?: IllegalStateException("Computer is unreachable")
    }

    suspend fun getServerInfo(baseUrl: String, token: String): RemoteServerInfo {
        val obj = executeJson(buildRequest(baseUrl, "/api/info", token)).jsonObject
        val urls = obj["urls"]?.jsonArray
            ?.mapNotNull { it.jsonPrimitive.contentOrNull?.let(::normalizeBaseUrl) }
            ?.filter { it.isNotEmpty() }
            .orEmpty()
        return RemoteServerInfo(
            version = obj["version"]?.jsonPrimitive?.contentOrNull.orEmpty(),
            pid = obj["pid"]?.jsonPrimitive?.intOrNull ?: 0,
            hostname = obj["hostname"]?.jsonPrimitive?.contentOrNull?.takeIf { it.isNotBlank() },
            urls = urls,
            persistentPty = obj["capabilities"]?.jsonObject?.get("persistentPty")?.jsonPrimitive?.booleanOrNull == true,
            deviceId = obj["deviceId"]?.jsonPrimitive?.contentOrNull?.trim()?.takeIf { it.isNotEmpty() },
        )
    }

    // ==================== Projects & Locations ====================

    suspend fun getLocation(baseUrl: String, token: String, directory: String? = null): RemoteLocationInfo {
        val q = locationQuery(directory)
        val path = if (q.isEmpty()) "/api/location" else "/api/location?$q"
        val obj = executeJson(buildRequest(baseUrl, path, token)).jsonObject
        val project = obj["project"]?.jsonObject
        return RemoteLocationInfo(
            directory = obj["directory"]?.jsonPrimitive?.contentOrNull.orEmpty(),
            projectId = project?.get("id")?.jsonPrimitive?.contentOrNull.orEmpty(),
            projectCanonical = project?.get("canonical")?.jsonPrimitive?.contentOrNull.orEmpty(),
        )
    }

    suspend fun listProjects(baseUrl: String, token: String): List<RemoteProjectInfo> {
        val arr = executeJson(buildRequest(baseUrl, "/api/project", token)).jsonArray
        return arr.mapNotNull { el ->
            val obj = el as? JsonObject ?: return@mapNotNull null
            val id = obj["id"]?.jsonPrimitive?.contentOrNull ?: return@mapNotNull null
            val canonical = obj["canonical"]?.jsonPrimitive?.contentOrNull ?: return@mapNotNull null
            RemoteProjectInfo(
                id = id,
                canonical = canonical,
                name = obj["name"]?.jsonPrimitive?.contentOrNull,
                vcs = obj["vcs"]?.jsonPrimitive?.contentOrNull,
            )
        }
    }

    // ==================== Sessions & Messages ====================

    suspend fun listSessions(
        baseUrl: String,
        token: String,
        directory: String? = null,
        limit: Int = 40,
    ): List<RemoteSessionInfo> {
        var path = "/api/session?limit=$limit"
        if (!directory.isNullOrBlank()) {
            path += "&directory=${encodeQuery(directory)}"
        }
        val obj = executeJson(buildRequest(baseUrl, path, token)).jsonObject
        val activeMap = runCatching { listActiveSessions(baseUrl, token) }.getOrDefault(emptySet())
        return obj["data"]?.jsonArray.orEmpty().mapNotNull { el ->
            parseSessionInfo(el as? JsonObject ?: return@mapNotNull null, activeMap)
        }
    }

    suspend fun listActiveSessions(baseUrl: String, token: String): Set<String> {
        val obj = executeJson(buildRequest(baseUrl, "/api/session/active", token)).jsonObject
        return obj["data"]?.jsonObject?.keys.orEmpty()
    }

    suspend fun createSession(
        baseUrl: String,
        token: String,
        directory: String? = null,
        title: String? = null,
        agent: String? = null,
        model: RemoteModelRef? = null,
    ): RemoteSessionInfo {
        val payload = buildJsonObject {
            if (!title.isNullOrBlank()) put("title", title)
            if (!agent.isNullOrBlank()) put("agent", agent)
            if (!directory.isNullOrBlank()) {
                put("location", buildJsonObject { put("directory", directory) })
            }
            if (model != null) {
                put("model", buildJsonObject {
                    put("id", model.id)
                    put("providerID", model.providerId)
                    if (!model.variant.isNullOrBlank()) put("variant", model.variant)
                })
            }
        }
        val obj = executeJson(buildRequest(baseUrl, "/api/session", token, "POST", payload.toString())).jsonObject
        val data = obj["data"]?.jsonObject ?: obj
        return parseSessionInfo(data, emptySet()) ?: error("Invalid session response")
    }

    suspend fun deleteSession(baseUrl: String, token: String, sessionId: String) {
        executeNoContent(buildRequest(baseUrl, "/api/session/${encodeQuery(sessionId)}", token, "DELETE"))
    }

    suspend fun switchSessionAgent(baseUrl: String, token: String, sessionId: String, agentId: String) {
        val payload = buildJsonObject { put("agent", agentId) }
        executeNoContent(buildRequest(baseUrl, "/api/session/${encodeQuery(sessionId)}/agent", token, "POST", payload.toString()))
    }

    suspend fun switchSessionModel(baseUrl: String, token: String, sessionId: String, model: RemoteModelRef) {
        val payload = buildJsonObject {
            put("model", buildJsonObject {
                put("id", model.id)
                put("providerID", model.providerId)
                if (!model.variant.isNullOrBlank()) put("variant", model.variant)
            })
        }
        executeNoContent(buildRequest(baseUrl, "/api/session/${encodeQuery(sessionId)}/model", token, "POST", payload.toString()))
    }

    suspend fun listMessages(
        baseUrl: String,
        token: String,
        sessionId: String,
        limit: Int = 100,
    ): List<RemoteChatMessage> {
        val obj = executeJson(
            buildRequest(baseUrl, "/api/session/${encodeQuery(sessionId)}/message?limit=$limit&order=desc", token),
        ).jsonObject
        val items = obj["data"]?.jsonArray.orEmpty()
            .mapNotNull { parseMessage(it as? JsonObject ?: return@mapNotNull null) }
            .reversed()
        return items
    }

    suspend fun sendPrompt(
        baseUrl: String,
        token: String,
        sessionId: String,
        text: String,
        attachments: List<Pair<String, String>> = emptyList(), // (name, dataUri)
    ) {
        val payload = buildJsonObject {
            put("text", text)
            if (attachments.isNotEmpty()) {
                put("files", buildJsonArray {
                    attachments.forEach { (name, uri) ->
                        add(buildJsonObject {
                            put("uri", uri)
                            if (name.isNotBlank()) put("name", name)
                        })
                    }
                })
            }
        }
        executeJson(buildRequest(baseUrl, "/api/session/${encodeQuery(sessionId)}/prompt", token, "POST", payload.toString()))
    }

    suspend fun runSessionCommand(
        baseUrl: String,
        token: String,
        sessionId: String,
        commandName: String,
        argsText: String,
    ) {
        val payload = buildJsonObject {
            put("name", commandName)
            put("text", argsText)
        }
        executeNoContent(buildRequest(baseUrl, "/api/session/${encodeQuery(sessionId)}/command", token, "POST", payload.toString()))
    }

    suspend fun interruptSession(baseUrl: String, token: String, sessionId: String) {
        executeNoContent(buildRequest(baseUrl, "/api/session/${encodeQuery(sessionId)}/interrupt", token, "POST", "{}"))
    }

    // ==================== Permissions & Forms (Questions) ====================

    suspend fun listPermissions(baseUrl: String, token: String, directory: String? = null): List<RemotePermissionRequest> {
        val q = locationQuery(directory)
        val path = if (q.isEmpty()) "/api/permission/request" else "/api/permission/request?$q"
        val obj = executeJson(buildRequest(baseUrl, path, token)).jsonObject
        return obj["data"]?.jsonArray.orEmpty().mapNotNull { parsePermissionRequest(it as? JsonObject ?: return@mapNotNull null) }
    }

    suspend fun replyPermission(
        baseUrl: String,
        token: String,
        sessionId: String,
        requestId: String,
        decision: String, // once | always | reject
        message: String? = null,
    ) {
        val payload = buildJsonObject {
            put("decision", decision)
            if (!message.isNullOrBlank()) put("message", message)
        }
        executeNoContent(
            buildRequest(
                baseUrl,
                "/api/session/${encodeQuery(sessionId)}/permission/${encodeQuery(requestId)}/reply",
                token,
                "POST",
                payload.toString(),
            ),
        )
    }

    suspend fun listForms(baseUrl: String, token: String, directory: String? = null): List<RemoteFormInfo> {
        val q = locationQuery(directory)
        val path = if (q.isEmpty()) "/api/form" else "/api/form?$q"
        val obj = executeJson(buildRequest(baseUrl, path, token)).jsonObject
        return obj["data"]?.jsonArray.orEmpty().mapNotNull { parseFormInfo(it as? JsonObject ?: return@mapNotNull null) }
    }

    suspend fun replyForm(
        baseUrl: String,
        token: String,
        sessionId: String,
        formId: String,
        answer: JsonObject,
    ) {
        val payload = buildJsonObject { put("answer", answer) }
        executeNoContent(
            buildRequest(
                baseUrl,
                "/api/session/${encodeQuery(sessionId)}/form/${encodeQuery(formId)}/reply",
                token,
                "POST",
                payload.toString(),
            ),
        )
    }

    suspend fun cancelForm(baseUrl: String, token: String, sessionId: String, formId: String) {
        executeNoContent(
            buildRequest(
                baseUrl,
                "/api/session/${encodeQuery(sessionId)}/form/${encodeQuery(formId)}",
                token,
                "DELETE",
            ),
        )
    }

    // ==================== Models, Agents, Commands, MCP, Skills ====================

    suspend fun listModels(baseUrl: String, token: String, directory: String? = null): List<RemoteModelInfo> {
        val q = locationQuery(directory)
        val path = if (q.isEmpty()) "/api/model" else "/api/model?$q"
        val obj = executeJson(buildRequest(baseUrl, path, token)).jsonObject
        return obj["data"]?.jsonArray.orEmpty().mapNotNull { el ->
            val m = el as? JsonObject ?: return@mapNotNull null
            val id = m["id"]?.jsonPrimitive?.contentOrNull ?: return@mapNotNull null
            val providerId = m["providerID"]?.jsonPrimitive?.contentOrNull ?: return@mapNotNull null
            val enabled = m["enabled"]?.jsonPrimitive?.booleanOrNull ?: true
            val variants = m["variants"]?.jsonArray?.mapNotNull { v ->
                (v as? JsonObject)?.get("id")?.jsonPrimitive?.contentOrNull
                    ?: (v as? JsonPrimitive)?.contentOrNull
            }.orEmpty()
            RemoteModelInfo(
                id = id,
                modelId = m["modelID"]?.jsonPrimitive?.contentOrNull ?: id,
                providerId = providerId,
                name = m["name"]?.jsonPrimitive?.contentOrNull ?: id,
                status = m["status"]?.jsonPrimitive?.contentOrNull ?: "active",
                enabled = enabled,
                contextLimit = m["limit"]?.jsonObject?.get("context")?.jsonPrimitive?.intOrNull ?: 200_000,
                variants = variants,
            )
        }
    }

    suspend fun listAgents(baseUrl: String, token: String, directory: String? = null): List<RemoteAgentInfo> {
        val q = locationQuery(directory)
        val path = if (q.isEmpty()) "/api/agent" else "/api/agent?$q"
        val obj = executeJson(buildRequest(baseUrl, path, token)).jsonObject
        return obj["data"]?.jsonArray.orEmpty().mapNotNull { el ->
            val a = el as? JsonObject ?: return@mapNotNull null
            val id = a["id"]?.jsonPrimitive?.contentOrNull ?: return@mapNotNull null
            RemoteAgentInfo(
                id = id,
                name = a["name"]?.jsonPrimitive?.contentOrNull ?: id,
                description = a["description"]?.jsonPrimitive?.contentOrNull.orEmpty(),
                mode = a["mode"]?.jsonPrimitive?.contentOrNull ?: "primary",
                hidden = a["hidden"]?.jsonPrimitive?.booleanOrNull == true,
            )
        }
    }

    suspend fun listCommands(baseUrl: String, token: String, directory: String? = null): List<RemoteCommandInfo> {
        val q = locationQuery(directory)
        val path = if (q.isEmpty()) "/api/command" else "/api/command?$q"
        val obj = executeJson(buildRequest(baseUrl, path, token)).jsonObject
        return obj["data"]?.jsonArray.orEmpty().mapNotNull { el ->
            val c = el as? JsonObject ?: return@mapNotNull null
            val name = c["name"]?.jsonPrimitive?.contentOrNull ?: return@mapNotNull null
            RemoteCommandInfo(
                name = name,
                description = c["description"]?.jsonPrimitive?.contentOrNull.orEmpty(),
            )
        }
    }

    suspend fun listMcpServers(baseUrl: String, token: String, directory: String? = null): List<RemoteMcpServer> {
        val q = locationQuery(directory)
        val path = if (q.isEmpty()) "/api/mcp" else "/api/mcp?$q"
        val obj = executeJson(buildRequest(baseUrl, path, token)).jsonObject
        return obj["data"]?.jsonArray.orEmpty().mapNotNull { el ->
            val m = el as? JsonObject ?: return@mapNotNull null
            val name = m["name"]?.jsonPrimitive?.contentOrNull ?: return@mapNotNull null
            val statusEl = m["status"]
            val statusStr = when (statusEl) {
                is JsonPrimitive -> statusEl.contentOrNull ?: "unknown"
                is JsonObject -> statusEl["status"]?.jsonPrimitive?.contentOrNull ?: "unknown"
                else -> "unknown"
            }
            val errStr = (statusEl as? JsonObject)?.get("error")?.jsonPrimitive?.contentOrNull
            RemoteMcpServer(
                name = name,
                title = m["title"]?.jsonPrimitive?.contentOrNull,
                status = statusStr,
                error = errStr,
            )
        }
    }

    suspend fun connectMcpServer(baseUrl: String, token: String, serverName: String, directory: String? = null) {
        val q = locationQuery(directory)
        val base = "/api/experimental/mcp/${encodeQuery(serverName)}/connect"
        executeNoContent(buildRequest(baseUrl, if (q.isEmpty()) base else "$base?$q", token, "POST"))
    }

    suspend fun disconnectMcpServer(baseUrl: String, token: String, serverName: String, directory: String? = null) {
        val q = locationQuery(directory)
        val base = "/api/experimental/mcp/${encodeQuery(serverName)}/disconnect"
        executeNoContent(buildRequest(baseUrl, if (q.isEmpty()) base else "$base?$q", token, "POST"))
    }

    suspend fun listSkills(baseUrl: String, token: String, directory: String? = null): List<RemoteSkillInfo> {
        val q = locationQuery(directory)
        val path = if (q.isEmpty()) "/api/skill" else "/api/skill?$q"
        val obj = executeJson(buildRequest(baseUrl, path, token)).jsonObject
        return obj["data"]?.jsonArray.orEmpty().mapNotNull { el ->
            val sk = el as? JsonObject ?: return@mapNotNull null
            val id = sk["id"]?.jsonPrimitive?.contentOrNull ?: return@mapNotNull null
            RemoteSkillInfo(
                id = id,
                name = sk["name"]?.jsonPrimitive?.contentOrNull ?: id,
                description = sk["description"]?.jsonPrimitive?.contentOrNull.orEmpty(),
                path = sk["path"]?.jsonPrimitive?.contentOrNull.orEmpty(),
            )
        }
    }

    // ==================== Filesystem & Git (VCS) ====================

    suspend fun listFiles(
        baseUrl: String,
        token: String,
        directory: String?,
        subPath: String? = null,
    ): List<RemoteFileEntry> {
        val loc = locationQuery(directory)
        var path = "/api/fs/list"
        val params = buildList {
            if (loc.isNotEmpty()) add(loc)
            if (!subPath.isNullOrBlank()) add("path=${encodeQuery(subPath)}")
        }
        if (params.isNotEmpty()) path += "?" + params.joinToString("&")
        val obj = executeJson(buildRequest(baseUrl, path, token)).jsonObject
        return obj["data"]?.jsonArray.orEmpty().mapNotNull { el ->
            val e = el as? JsonObject ?: return@mapNotNull null
            val p = e["path"]?.jsonPrimitive?.contentOrNull ?: return@mapNotNull null
            val t = e["type"]?.jsonPrimitive?.contentOrNull ?: "file"
            RemoteFileEntry(path = p, type = t)
        }
    }

    suspend fun findFiles(
        baseUrl: String,
        token: String,
        directory: String?,
        query: String,
        limit: Int = 50,
    ): List<RemoteFileEntry> {
        val loc = locationQuery(directory)
        val params = buildList {
            if (loc.isNotEmpty()) add(loc)
            add("query=${encodeQuery(query)}")
            add("limit=$limit")
        }
        val obj = executeJson(buildRequest(baseUrl, "/api/fs/find?" + params.joinToString("&"), token)).jsonObject
        return obj["data"]?.jsonArray.orEmpty().mapNotNull { el ->
            val e = el as? JsonObject ?: return@mapNotNull null
            val p = e["path"]?.jsonPrimitive?.contentOrNull ?: return@mapNotNull null
            val t = e["type"]?.jsonPrimitive?.contentOrNull ?: "file"
            RemoteFileEntry(path = p, type = t)
        }
    }

    suspend fun readFileText(
        baseUrl: String,
        token: String,
        directory: String?,
        relativePath: String,
    ): String = withContext(Dispatchers.IO) {
        val encodedSegments = relativePath.trimStart('/').split('/').joinToString("/") { encodeQuery(it).replace("+", "%20") }
        val loc = locationQuery(directory)
        val path = "/api/fs/read/$encodedSegments" + if (loc.isNotEmpty()) "?$loc" else ""
        val req = Request.Builder()
            .url(normalizeBaseUrl(baseUrl) + path)
            .header("Authorization", basicAuthHeader(token))
            .get()
            .build()
        http.newCall(req).execute().use { resp ->
            val bytes = resp.body.bytes()
            if (!resp.isSuccessful) {
                throw RemoteCliException(resp.code, "Read failed (${resp.code})")
            }
            if (bytes.size > 1_000_000) {
                String(bytes, 0, 1_000_000, Charsets.UTF_8) + "\n\n… (truncated at 1 MB)"
            } else {
                String(bytes, Charsets.UTF_8)
            }
        }
    }

    suspend fun writeFileText(
        baseUrl: String,
        token: String,
        directory: String?,
        relativePath: String,
        content: String,
    ) {
        val loc = locationQuery(directory)
        val params = buildList {
            if (loc.isNotEmpty()) add(loc)
            add("path=${encodeQuery(relativePath)}")
        }
        val req = buildRequest(
            baseUrl = baseUrl,
            pathAndQuery = "/api/experimental/fs/write?" + params.joinToString("&"),
            token = token,
            method = "POST",
            rawBytes = content.toByteArray(Charsets.UTF_8),
            rawContentType = "application/octet-stream",
        )
        executeJson(req)
    }

    suspend fun getVcsInfo(baseUrl: String, token: String, directory: String?): RemoteVcsInfo {
        val q = locationQuery(directory)
        val obj = executeJson(buildRequest(baseUrl, if (q.isEmpty()) "/api/vcs" else "/api/vcs?$q", token)).jsonObject
        val data = obj["data"]?.jsonObject ?: obj
        val branch = data["branch"]?.jsonObject
        return RemoteVcsInfo(
            provider = data["provider"]?.jsonPrimitive?.contentOrNull,
            currentBranch = branch?.get("current")?.jsonPrimitive?.contentOrNull,
            defaultBranch = branch?.get("default")?.jsonPrimitive?.contentOrNull,
        )
    }

    suspend fun getVcsStatus(baseUrl: String, token: String, directory: String?): List<RemoteVcsFileStatus> {
        val q = locationQuery(directory)
        val obj = executeJson(buildRequest(baseUrl, if (q.isEmpty()) "/api/vcs/status" else "/api/vcs/status?$q", token)).jsonObject
        return obj["data"]?.jsonArray.orEmpty().mapNotNull { el ->
            val s = el as? JsonObject ?: return@mapNotNull null
            val file = s["file"]?.jsonPrimitive?.contentOrNull ?: return@mapNotNull null
            RemoteVcsFileStatus(
                file = file,
                additions = s["additions"]?.jsonPrimitive?.intOrNull ?: 0,
                deletions = s["deletions"]?.jsonPrimitive?.intOrNull ?: 0,
                status = s["status"]?.jsonPrimitive?.contentOrNull ?: "modified",
            )
        }
    }

    suspend fun getVcsDiff(
        baseUrl: String,
        token: String,
        directory: String?,
        mode: String = "working",
    ): List<RemoteFileDiff> {
        val loc = locationQuery(directory)
        val params = buildList {
            if (loc.isNotEmpty()) add(loc)
            add("mode=${encodeQuery(mode)}")
        }
        val obj = executeJson(buildRequest(baseUrl, "/api/vcs/diff?" + params.joinToString("&"), token)).jsonObject
        return obj["data"]?.jsonArray.orEmpty().mapNotNull { el ->
            val d = el as? JsonObject ?: return@mapNotNull null
            val file = d["file"]?.jsonPrimitive?.contentOrNull ?: return@mapNotNull null
            RemoteFileDiff(
                file = file,
                patch = d["patch"]?.jsonPrimitive?.contentOrNull.orEmpty(),
                additions = d["additions"]?.jsonPrimitive?.intOrNull ?: 0,
                deletions = d["deletions"]?.jsonPrimitive?.intOrNull ?: 0,
                status = d["status"]?.jsonPrimitive?.contentOrNull ?: "modified",
            )
        }
    }

    // ==================== PTY (Remote Terminal) ====================

    suspend fun listPtys(baseUrl: String, token: String, directory: String?): List<RemotePtyInfo> {
        val q = locationQuery(directory)
        val obj = executeJson(buildRequest(baseUrl, if (q.isEmpty()) "/api/pty" else "/api/pty?$q", token)).jsonObject
        return obj["data"]?.jsonArray.orEmpty().mapNotNull { parsePtyInfo(it as? JsonObject ?: return@mapNotNull null) }
    }

    suspend fun createPty(
        baseUrl: String,
        token: String,
        directory: String?,
        title: String? = null,
    ): RemotePtyInfo {
        val q = locationQuery(directory)
        val payload = buildJsonObject {
            if (!directory.isNullOrBlank()) put("cwd", directory)
            if (!title.isNullOrBlank()) put("title", title)
        }
        val obj = executeJson(
            buildRequest(baseUrl, if (q.isEmpty()) "/api/pty" else "/api/pty?$q", token, "POST", payload.toString()),
        ).jsonObject
        val data = obj["data"]?.jsonObject ?: obj
        return parsePtyInfo(data) ?: error("Invalid PTY response")
    }

    suspend fun resizePty(
        baseUrl: String,
        token: String,
        ptyId: String,
        directory: String?,
        cols: Int,
        rows: Int,
    ) {
        val q = locationQuery(directory)
        val payload = buildJsonObject {
            put("size", buildJsonObject {
                put("cols", cols.coerceIn(20, 400))
                put("rows", rows.coerceIn(5, 200))
            })
        }
        val base = "/api/pty/${encodeQuery(ptyId)}"
        executeJson(buildRequest(baseUrl, if (q.isEmpty()) base else "$base?$q", token, "PUT", payload.toString()))
    }

    suspend fun removePty(baseUrl: String, token: String, ptyId: String, directory: String?) {
        val q = locationQuery(directory)
        val base = "/api/pty/${encodeQuery(ptyId)}"
        executeNoContent(buildRequest(baseUrl, if (q.isEmpty()) base else "$base?$q", token, "DELETE"))
    }

    fun openPtyWebSocket(
        baseUrl: String,
        token: String,
        ptyId: String,
        directory: String?,
        cursor: Long? = null,
        listener: WebSocketListener,
    ): WebSocket {
        val normalized = normalizeBaseUrl(baseUrl)
        val wsBase = when {
            normalized.startsWith("https://") -> "wss://" + normalized.removePrefix("https://")
            normalized.startsWith("http://") -> "ws://" + normalized.removePrefix("http://")
            else -> "ws://$normalized"
        }
        val loc = locationQuery(directory)
        val params = buildList {
            if (loc.isNotEmpty()) add(loc)
            if (cursor != null) add("cursor=$cursor")
        }
        val fullUrl = "$wsBase/api/pty/${encodeQuery(ptyId)}/connect" +
            if (params.isNotEmpty()) "?" + params.joinToString("&") else ""
        val request = Request.Builder()
            .url(fullUrl)
            .header("Authorization", basicAuthHeader(token))
            .build()
        return streamHttp.newWebSocket(request, listener)
    }

    // ==================== SSE Event Stream ====================

    /**
     * Subscribes to `GET /api/event` SSE stream until cancelled or disconnected.
     */
    suspend fun streamEvents(
        baseUrl: String,
        token: String,
        onCallCreated: (Call) -> Unit = {},
        onConnected: () -> Unit,
        onEvent: (RemoteSseEvent) -> Unit,
    ) = withContext(Dispatchers.IO) {
        val req = Request.Builder()
            .url(normalizeBaseUrl(baseUrl) + "/api/event")
            .header("Accept", "text/event-stream")
            .header("Cache-Control", "no-cache")
            .header("Authorization", basicAuthHeader(token))
            .get()
            .build()
        val call = streamHttp.newCall(req)
        onCallCreated(call)
        call.execute().use { resp ->
            if (!resp.isSuccessful) {
                throw RemoteCliException(resp.code, "Event stream failed (${resp.code})")
            }
            onConnected()
            BufferedReader(InputStreamReader(resp.body.byteStream(), Charsets.UTF_8)).use { reader ->
                val dataBuffer = StringBuilder()
                while (currentCoroutineContext().isActive) {
                    val line = reader.readLine() ?: break
                    when {
                        line.startsWith("data:") -> {
                            if (dataBuffer.isNotEmpty()) dataBuffer.append('\n')
                            dataBuffer.append(line.removePrefix("data:").trimStart())
                        }
                        line.isEmpty() -> {
                            if (dataBuffer.isNotEmpty()) {
                                val payload = dataBuffer.toString()
                                dataBuffer.clear()
                                parseSseEvent(payload)?.let(onEvent)
                            }
                        }
                    }
                }
            }
        }
    }

    // ==================== JSON Parsers ====================

    private fun parseSseEvent(rawPayload: String): RemoteSseEvent? {
        val el = runCatching { json.parseToJsonElement(rawPayload) }.getOrNull() ?: return null
        val obj = el as? JsonObject ?: return null
        val type = obj["type"]?.jsonPrimitive?.contentOrNull ?: return null
        val id = obj["id"]?.jsonPrimitive?.contentOrNull.orEmpty()
        val data = obj["data"] as? JsonObject ?: JsonObject(emptyMap())
        val locDir = obj["location"]?.jsonObject?.get("directory")?.jsonPrimitive?.contentOrNull
        return RemoteSseEvent(id = id, type = type, locationDirectory = locDir, data = data, raw = el)
    }

    fun parseSessionInfo(obj: JsonObject, activeIds: Set<String>): RemoteSessionInfo? {
        val id = obj["id"]?.jsonPrimitive?.contentOrNull ?: return null
        val locationDir = obj["location"]?.jsonObject?.get("directory")?.jsonPrimitive?.contentOrNull.orEmpty()
        val time = obj["time"]?.jsonObject
        val tokens = obj["tokens"]?.jsonObject
        val modelObj = obj["model"]?.jsonObject
        val modelRef = modelObj?.let {
            val mid = it["id"]?.jsonPrimitive?.contentOrNull
            val pid = it["providerID"]?.jsonPrimitive?.contentOrNull
            if (mid != null && pid != null) {
                RemoteModelRef(providerId = pid, id = mid, variant = it["variant"]?.jsonPrimitive?.contentOrNull)
            } else null
        }
        return RemoteSessionInfo(
            id = id,
            title = obj["title"]?.jsonPrimitive?.contentOrNull.orEmpty(),
            directory = locationDir,
            projectId = obj["projectID"]?.jsonPrimitive?.contentOrNull.orEmpty(),
            agent = obj["agent"]?.jsonPrimitive?.contentOrNull,
            model = modelRef,
            costUsd = obj["cost"]?.jsonPrimitive?.doubleOrNull ?: 0.0,
            inputTokens = tokens?.get("input")?.jsonPrimitive?.longOrNull ?: 0L,
            outputTokens = tokens?.get("output")?.jsonPrimitive?.longOrNull ?: 0L,
            outcome = obj["outcome"]?.jsonPrimitive?.contentOrNull,
            createdMs = time?.get("created")?.jsonPrimitive?.longOrNull ?: 0L,
            updatedMs = time?.get("updated")?.jsonPrimitive?.longOrNull ?: 0L,
            isBusy = id in activeIds,
            parentId = obj["parentID"]?.jsonPrimitive?.contentOrNull,
        )
    }

    fun parseMessage(obj: JsonObject): RemoteChatMessage? {
        val id = obj["id"]?.jsonPrimitive?.contentOrNull ?: return null
        val type = obj["type"]?.jsonPrimitive?.contentOrNull ?: return null
        val createdMs = obj["time"]?.jsonObject?.get("created")?.jsonPrimitive?.longOrNull ?: System.currentTimeMillis()
        return when (type) {
            "user" -> RemoteChatMessage(
                id = id,
                type = "user",
                text = obj["text"]?.jsonPrimitive?.contentOrNull.orEmpty(),
                createdMs = createdMs,
            )
            "assistant" -> {
                val contentArr = obj["content"] as? JsonArray
                val parts = contentArr.orEmpty().mapIndexedNotNull { idx, item ->
                    val part = item as? JsonObject ?: return@mapIndexedNotNull null
                    when (part["type"]?.jsonPrimitive?.contentOrNull) {
                        "text" -> RemoteMessagePart.Text(idx, part["text"]?.jsonPrimitive?.contentOrNull.orEmpty())
                        "reasoning" -> RemoteMessagePart.Reasoning(idx, part["text"]?.jsonPrimitive?.contentOrNull.orEmpty())
                        "tool" -> {
                            val tid = part["id"]?.jsonPrimitive?.contentOrNull ?: "tool_$idx"
                            val tname = part["name"]?.jsonPrimitive?.contentOrNull ?: "tool"
                            val st = part["state"]?.jsonObject
                            val status = st?.get("status")?.jsonPrimitive?.contentOrNull ?: "running"
                            val inputSummary = formatToolInputSummary(st?.get("input"))
                            val outputSummary = extractToolContentText(st?.get("content"))
                            val errMsg = st?.get("error")?.let(::extractErrorMessage)
                            RemoteMessagePart.ToolCall(
                                id = tid,
                                name = tname,
                                status = status,
                                inputSummary = inputSummary,
                                outputSummary = outputSummary,
                                errorMessage = errMsg,
                            )
                        }
                        else -> null
                    }
                }
                val modelObj = obj["model"]?.jsonObject
                val modelRef = modelObj?.let {
                    val mid = it["id"]?.jsonPrimitive?.contentOrNull
                    val pid = it["providerID"]?.jsonPrimitive?.contentOrNull
                    if (mid != null && pid != null) RemoteModelRef(pid, mid, it["variant"]?.jsonPrimitive?.contentOrNull) else null
                }
                val tokens = obj["tokens"]?.jsonObject
                RemoteChatMessage(
                    id = id,
                    type = "assistant",
                    parts = parts,
                    agent = obj["agent"]?.jsonPrimitive?.contentOrNull,
                    model = modelRef,
                    error = obj["error"]?.let(::extractErrorMessage),
                    costUsd = obj["cost"]?.jsonPrimitive?.doubleOrNull,
                    inputTokens = tokens?.get("input")?.jsonPrimitive?.longOrNull,
                    outputTokens = tokens?.get("output")?.jsonPrimitive?.longOrNull,
                    createdMs = createdMs,
                )
            }
            "shell" -> RemoteChatMessage(
                id = id,
                type = "shell",
                shellCommand = obj["command"]?.jsonPrimitive?.contentOrNull.orEmpty(),
                shellStatus = obj["status"]?.jsonPrimitive?.contentOrNull.orEmpty(),
                shellExitCode = obj["exit"]?.jsonPrimitive?.intOrNull,
                shellOutput = obj["output"]?.jsonObject?.get("text")?.jsonPrimitive?.contentOrNull
                    ?: obj["output"]?.jsonPrimitive?.contentOrNull,
                createdMs = createdMs,
            )
            "skill" -> RemoteChatMessage(
                id = id,
                type = "skill",
                text = "Loaded skill: ${obj["name"]?.jsonPrimitive?.contentOrNull.orEmpty()}",
                createdMs = createdMs,
            )
            "system", "synthetic" -> RemoteChatMessage(
                id = id,
                type = type,
                text = obj["description"]?.jsonPrimitive?.contentOrNull
                    ?: obj["text"]?.jsonPrimitive?.contentOrNull.orEmpty(),
                createdMs = createdMs,
            )
            "compaction" -> RemoteChatMessage(
                id = id,
                type = "compaction",
                text = "Conversation context compacted",
                createdMs = createdMs,
            )
            else -> null
        }
    }

    fun parsePermissionRequest(obj: JsonObject): RemotePermissionRequest? {
        val id = obj["id"]?.jsonPrimitive?.contentOrNull ?: return null
        val sessionId = obj["sessionID"]?.jsonPrimitive?.contentOrNull ?: return null
        val action = obj["action"]?.jsonPrimitive?.contentOrNull ?: "action"
        val resources = obj["resources"]?.jsonArray?.mapNotNull { it.jsonPrimitive.contentOrNull }.orEmpty()
        val metadata = obj["metadata"]?.jsonObject
        val metaSummary = metadata?.entries?.take(4)?.joinToString("\n") { (k, v) ->
            "$k: ${v.toString().trim('"').take(240)}"
        }?.takeIf { it.isNotBlank() }
        return RemotePermissionRequest(
            id = id,
            sessionId = sessionId,
            action = action,
            resources = resources,
            message = obj["message"]?.jsonPrimitive?.contentOrNull,
            metadataSummary = metaSummary,
        )
    }

    fun parseFormInfo(obj: JsonObject): RemoteFormInfo? {
        val id = obj["id"]?.jsonPrimitive?.contentOrNull ?: return null
        val sessionId = obj["sessionID"]?.jsonPrimitive?.contentOrNull ?: return null
        val title = obj["title"]?.jsonPrimitive?.contentOrNull ?: "Input needed"
        val fields = obj["fields"]?.jsonArray.orEmpty().mapNotNull { el ->
            val f = el as? JsonObject ?: return@mapNotNull null
            val key = f["key"]?.jsonPrimitive?.contentOrNull ?: return@mapNotNull null
            val type = f["type"]?.jsonPrimitive?.contentOrNull ?: "string"
            val options = f["options"]?.jsonArray.orEmpty().mapNotNull { optEl ->
                val o = optEl as? JsonObject ?: return@mapNotNull null
                val v = o["value"]?.jsonPrimitive?.contentOrNull ?: return@mapNotNull null
                RemoteFormOption(
                    value = v,
                    label = o["label"]?.jsonPrimitive?.contentOrNull ?: v,
                    description = o["description"]?.jsonPrimitive?.contentOrNull,
                )
            }
            val defEl = f["default"]
            RemoteFormField(
                key = key,
                type = type,
                title = f["title"]?.jsonPrimitive?.contentOrNull,
                description = f["description"]?.jsonPrimitive?.contentOrNull,
                required = f["required"]?.jsonPrimitive?.booleanOrNull == true,
                placeholder = f["placeholder"]?.jsonPrimitive?.contentOrNull,
                defaultValue = (defEl as? JsonPrimitive)?.contentOrNull,
                defaultBool = (defEl as? JsonPrimitive)?.booleanOrNull,
                defaultList = (defEl as? JsonArray)?.mapNotNull { it.jsonPrimitive.contentOrNull }.orEmpty(),
                options = options,
                allowCustom = f["custom"]?.jsonPrimitive?.booleanOrNull == true,
                externalUrl = f["url"]?.jsonPrimitive?.contentOrNull,
            )
        }
        return RemoteFormInfo(id = id, sessionId = sessionId, title = title, fields = fields)
    }

    private fun parsePtyInfo(obj: JsonObject): RemotePtyInfo? {
        val id = obj["id"]?.jsonPrimitive?.contentOrNull ?: return null
        return RemotePtyInfo(
            id = id,
            title = obj["title"]?.jsonPrimitive?.contentOrNull.orEmpty().ifBlank { "Terminal" },
            command = obj["command"]?.jsonPrimitive?.contentOrNull.orEmpty(),
            cwd = obj["cwd"]?.jsonPrimitive?.contentOrNull.orEmpty(),
            status = obj["status"]?.jsonPrimitive?.contentOrNull ?: "running",
            pid = obj["pid"]?.jsonPrimitive?.intOrNull ?: 0,
            exitCode = obj["exitCode"]?.jsonPrimitive?.intOrNull,
        )
    }

    fun formatToolInputSummary(input: JsonElement?): String {
        if (input == null || input is JsonNull) return ""
        return when (input) {
            is JsonPrimitive -> input.contentOrNull.orEmpty().take(320)
            is JsonObject -> {
                val cmd = input["command"]?.jsonPrimitive?.contentOrNull
                val file = input["filePath"]?.jsonPrimitive?.contentOrNull
                    ?: input["path"]?.jsonPrimitive?.contentOrNull
                    ?: input["file"]?.jsonPrimitive?.contentOrNull
                val pattern = input["pattern"]?.jsonPrimitive?.contentOrNull
                when {
                    !cmd.isNullOrBlank() -> cmd.take(320)
                    !file.isNullOrBlank() -> file.take(320)
                    !pattern.isNullOrBlank() -> pattern.take(320)
                    else -> input.entries.take(3).joinToString(" · ") { (k, v) ->
                        "$k=${v.toString().trim('"').take(100)}"
                    }.take(320)
                }
            }
            else -> input.toString().take(320)
        }
    }

    fun extractToolContentText(content: JsonElement?): String {
        val arr = content as? JsonArray ?: return ""
        return arr.mapNotNull { el ->
            val obj = el as? JsonObject ?: return@mapNotNull null
            obj["text"]?.jsonPrimitive?.contentOrNull
        }.joinToString("\n").take(4000)
    }

    fun extractErrorMessage(err: JsonElement?): String? {
        if (err == null || err is JsonNull) return null
        return when (err) {
            is JsonPrimitive -> err.contentOrNull
            is JsonObject -> {
                err["message"]?.jsonPrimitive?.contentOrNull
                    ?: err["data"]?.jsonObject?.get("message")?.jsonPrimitive?.contentOrNull
                    ?: err["name"]?.jsonPrimitive?.contentOrNull
                    ?: err.toString().take(300)
            }
            else -> err.toString().take(300)
        }
    }

    companion object {
        private val JSON_MEDIA = "application/json; charset=utf-8".toMediaType()
    }
}

class RemoteCliException(
    val statusCode: Int,
    override val message: String,
) : Exception(message)
