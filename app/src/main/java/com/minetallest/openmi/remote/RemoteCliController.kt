package com.minetallest.openmi.remote

import android.util.Log
import com.minetallest.openmi.data.OpenmiApi
import com.minetallest.openmi.data.SettingsStore
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.doubleOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.longOrNull
import okhttp3.Call
import okhttp3.WebSocket
import okhttp3.WebSocketListener
import java.util.UUID

/**
 * Application-scoped controller for peer-to-peer remote control of paired Openmi CLI/Desktop servers.
 * Keeps SSE streaming, session updates, pending approvals/questions, and local notifications
 * alive across tab switches and backgrounding, with automatic reconnection and optional
 * Openmi Cloud URL refresh when a Cloudflare Quick Tunnel restarts.
 */
class RemoteCliController(
    private val store: SettingsStore,
    val client: RemoteCliClient = RemoteCliClient(),
    private val api: OpenmiApi? = null,
    private val ensureForegroundService: () -> Unit = {},
    private val notifyApprovalNeeded: (pcName: String, action: String, summary: String) -> Unit = { _, _, _ -> },
    private val notifyQuestionNeeded: (pcName: String, title: String) -> Unit = { _, _ -> },
    private val notifySessionFinished: (pcName: String, title: String, isError: Boolean) -> Unit = { _, _, _ -> },
) {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    val pairedComputers: StateFlow<List<PairedComputer>> = store.pairedComputers

    private val _activeComputer = MutableStateFlow<PairedComputer?>(null)
    val activeComputer: StateFlow<PairedComputer?> = _activeComputer.asStateFlow()

    val isRemoteMode: Boolean get() = _activeComputer.value != null

    private val _connectionState = MutableStateFlow(RemoteConnectionState.DISCONNECTED)
    val connectionState: StateFlow<RemoteConnectionState> = _connectionState.asStateFlow()

    private val _connectionError = MutableStateFlow<String?>(null)
    val connectionError: StateFlow<String?> = _connectionError.asStateFlow()

    private val _serverInfo = MutableStateFlow<RemoteServerInfo?>(null)
    val serverInfo: StateFlow<RemoteServerInfo?> = _serverInfo.asStateFlow()

    private val _activeDirectory = MutableStateFlow("")
    val activeDirectory: StateFlow<String> = _activeDirectory.asStateFlow()

    private val _projects = MutableStateFlow<List<RemoteProjectInfo>>(emptyList())
    val projects: StateFlow<List<RemoteProjectInfo>> = _projects.asStateFlow()

    private val _sessions = MutableStateFlow<List<RemoteSessionInfo>>(emptyList())
    val sessions: StateFlow<List<RemoteSessionInfo>> = _sessions.asStateFlow()

    private val _activeSessionId = MutableStateFlow<String?>(null)
    val activeSessionId: StateFlow<String?> = _activeSessionId.asStateFlow()

    private val _messages = MutableStateFlow<List<RemoteChatMessage>>(emptyList())
    val messages: StateFlow<List<RemoteChatMessage>> = _messages.asStateFlow()

    private val _isLoadingMessages = MutableStateFlow(false)
    val isLoadingMessages: StateFlow<Boolean> = _isLoadingMessages.asStateFlow()

    private val _isSessionBusy = MutableStateFlow(false)
    val isSessionBusy: StateFlow<Boolean> = _isSessionBusy.asStateFlow()

    private val _pendingPermissions = MutableStateFlow<List<RemotePermissionRequest>>(emptyList())
    val pendingPermissions: StateFlow<List<RemotePermissionRequest>> = _pendingPermissions.asStateFlow()

    private val _pendingForms = MutableStateFlow<List<RemoteFormInfo>>(emptyList())
    val pendingForms: StateFlow<List<RemoteFormInfo>> = _pendingForms.asStateFlow()

    private val _models = MutableStateFlow<List<RemoteModelInfo>>(emptyList())
    val models: StateFlow<List<RemoteModelInfo>> = _models.asStateFlow()

    private val _agents = MutableStateFlow<List<RemoteAgentInfo>>(emptyList())
    val agents: StateFlow<List<RemoteAgentInfo>> = _agents.asStateFlow()

    private val _commands = MutableStateFlow<List<RemoteCommandInfo>>(emptyList())
    val commands: StateFlow<List<RemoteCommandInfo>> = _commands.asStateFlow()

    private val _mcpServers = MutableStateFlow<List<RemoteMcpServer>>(emptyList())
    val mcpServers: StateFlow<List<RemoteMcpServer>> = _mcpServers.asStateFlow()

    private val _skills = MutableStateFlow<List<RemoteSkillInfo>>(emptyList())
    val skills: StateFlow<List<RemoteSkillInfo>> = _skills.asStateFlow()

    private val _ptys = MutableStateFlow<List<RemotePtyInfo>>(emptyList())
    val ptys: StateFlow<List<RemotePtyInfo>> = _ptys.asStateFlow()

    private val _files = MutableStateFlow<List<RemoteFileEntry>>(emptyList())
    val files: StateFlow<List<RemoteFileEntry>> = _files.asStateFlow()

    private val _currentSubPath = MutableStateFlow("")
    val currentSubPath: StateFlow<String> = _currentSubPath.asStateFlow()

    private val _isLoadingFiles = MutableStateFlow(false)
    val isLoadingFiles: StateFlow<Boolean> = _isLoadingFiles.asStateFlow()

    private val _vcsInfo = MutableStateFlow<RemoteVcsInfo?>(null)
    val vcsInfo: StateFlow<RemoteVcsInfo?> = _vcsInfo.asStateFlow()

    private val _vcsStatus = MutableStateFlow<List<RemoteVcsFileStatus>>(emptyList())
    val vcsStatus: StateFlow<List<RemoteVcsFileStatus>> = _vcsStatus.asStateFlow()

    private val _vcsDiff = MutableStateFlow<List<RemoteFileDiff>>(emptyList())
    val vcsDiff: StateFlow<List<RemoteFileDiff>> = _vcsDiff.asStateFlow()

    private var connectionJob: Job? = null
    @Volatile
    private var activeSseCall: Call? = null
    @Volatile
    private var appInForeground: Boolean = true

    init {
        val lastActiveId = store.settings.value.activeRemoteComputerId
        if (lastActiveId.isNotBlank()) {
            val saved = store.pairedComputers.value.firstOrNull { it.id == lastActiveId }
            if (saved != null) {
                connectToComputer(saved.id)
            }
        }
    }

    fun setAppForeground(foreground: Boolean) {
        appInForeground = foreground
    }

    // ==================== Pairing & Lifecycle ====================

    /**
     * Pairs a new (or re-paired) computer from a QR code payload, pasted link, deep link,
     * or manual URL + pairing code / password. Persists the signed session token locally
     * in encrypted storage and immediately connects.
     */
    suspend fun pairComputer(
        rawQrOrLink: String = "",
        manualUrl: String = "",
        manualCode: String = "",
        manualPassword: String = "",
        customName: String = "",
    ): Result<PairedComputer> = runCatching {
        val parsed = if (rawQrOrLink.isNotBlank()) client.parsePairingInput(rawQrOrLink) else null
        val manualParsed = if (manualUrl.isNotBlank()) client.parsePairingInput(manualUrl) else null
        val candidateUrls = buildList {
            if (manualParsed != null) addAll(manualParsed.urls)
            if (parsed != null) addAll(parsed.urls)
        }.distinct()
        require(candidateUrls.isNotEmpty()) { "Enter or scan a valid Openmi CLI server URL or pairing link." }

        val code = manualCode.trim().ifBlank { parsed?.code.orEmpty() }.ifBlank { manualParsed?.code.orEmpty() }
        val password = manualPassword.trim().ifBlank { parsed?.password.orEmpty() }.ifBlank { manualParsed?.password.orEmpty() }

        val (reachableUrl, token, info) = when {
            code.isNotEmpty() -> {
                val (url, pair) = client.pairWithCode(candidateUrls, code)
                Triple(url, pair.first, pair.second)
            }
            password.isNotEmpty() -> {
                val temp = PairedComputer(
                    id = "probe",
                    name = "",
                    urls = candidateUrls,
                    activeUrl = candidateUrls.first(),
                    sessionToken = password,
                )
                val (url, serverInfo) = client.connectExisting(temp)
                Triple(url, password, serverInfo)
            }
            else -> error("Pairing code or server password is required. Run `openmi pair` on your computer.")
        }

        // Keep user-supplied static URLs first, followed by reachable non-loopback URLs advertised by the server.
        val mergedUrls = buildList {
            add(reachableUrl)
            addAll(candidateUrls)
            info.urls.filterNot(::isLoopbackUrl).forEach(::add)
        }.distinct()

        val resolvedName = customName.trim()
            .ifBlank { parsed?.suggestedName.orEmpty() }
            .ifBlank { info.hostname.orEmpty() }
            .ifBlank { reachableUrl.removePrefix("https://").removePrefix("http://").substringBefore('/') }

        val resolvedDeviceId = info.deviceId?.takeIf { it.isNotBlank() }
            ?: parsed?.deviceId?.takeIf { it.isNotBlank() }
            ?: ""

        // Reuse existing computer entry if the deviceId, hostname, or URL matches, so re-pairing updates in place.
        val existing = store.pairedComputers.value.firstOrNull { prev ->
            (resolvedDeviceId.isNotEmpty() && prev.deviceId == resolvedDeviceId) ||
                (info.hostname != null && prev.name.equals(info.hostname, ignoreCase = true)) ||
                prev.urls.any { it in mergedUrls }
        }

        val now = System.currentTimeMillis()
        val computer = PairedComputer(
            id = existing?.id ?: ("pc_" + UUID.randomUUID().toString().replace("-", "").take(12)),
            name = resolvedName,
            urls = mergedUrls,
            activeUrl = reachableUrl,
            sessionToken = token,
            serverVersion = info.version,
            lastDirectory = existing?.lastDirectory.orEmpty(),
            pairedAtMs = existing?.pairedAtMs ?: now,
            lastConnectedAtMs = now,
            deviceId = resolvedDeviceId.ifBlank { existing?.deviceId.orEmpty() },
        )
        store.upsertPairedComputer(computer)
        connectToComputer(computer.id)
        computer
    }

    fun connectToComputer(computerId: String) {
        val computer = store.pairedComputers.value.firstOrNull { it.id == computerId } ?: return
        stopConnectionLoop()
        _activeComputer.value = computer
        _connectionError.value = null
        _connectionState.value = RemoteConnectionState.CONNECTING
        _activeDirectory.value = computer.lastDirectory
        _currentSubPath.value = ""
        _sessions.value = emptyList()
        _activeSessionId.value = null
        _messages.value = emptyList()
        _pendingPermissions.value = emptyList()
        _pendingForms.value = emptyList()
        _files.value = emptyList()
        _vcsInfo.value = null
        _vcsStatus.value = emptyList()
        _vcsDiff.value = emptyList()
        _ptys.value = emptyList()
        store.updateSettings { it.copy(activeRemoteComputerId = computer.id) }
        ensureForegroundService()
        startConnectionLoop(computer.id)
    }

    fun disconnectToLocal() {
        stopConnectionLoop()
        _activeComputer.value = null
        _connectionState.value = RemoteConnectionState.DISCONNECTED
        _connectionError.value = null
        _serverInfo.value = null
        _sessions.value = emptyList()
        _activeSessionId.value = null
        _messages.value = emptyList()
        _isSessionBusy.value = false
        _pendingPermissions.value = emptyList()
        _pendingForms.value = emptyList()
        _ptys.value = emptyList()
        store.updateSettings { it.copy(activeRemoteComputerId = "") }
    }

    fun reconnectNow() {
        val current = _activeComputer.value ?: return
        connectToComputer(current.id)
    }

    fun updateComputerMetadata(computerId: String, newName: String, newUrls: List<String>) {
        val existing = store.pairedComputers.value.firstOrNull { it.id == computerId } ?: return
        val cleaned = newUrls.map { it.trim().trimEnd('/') }.filter { it.isNotEmpty() }.distinct()
        if (cleaned.isEmpty()) return
        val updated = existing.copy(
            name = newName.trim().ifBlank { existing.name },
            urls = cleaned,
            activeUrl = if (existing.activeUrl in cleaned) existing.activeUrl else cleaned.first(),
        )
        store.upsertPairedComputer(updated)
        if (_activeComputer.value?.id == computerId) {
            _activeComputer.value = updated
            reconnectNow()
        }
    }

    fun removeComputer(computerId: String) {
        if (_activeComputer.value?.id == computerId) {
            disconnectToLocal()
        }
        store.removePairedComputer(computerId)
    }

    private fun stopConnectionLoop() {
        runCatching { activeSseCall?.cancel() }
        activeSseCall = null
        connectionJob?.cancel()
        connectionJob = null
    }

    /**
     * Fetches the latest Cloudflare Tunnel URL for this paired Desktop from Openmi Cloud
     * (`user_remote_devices`) so Android auto-reconnects seamlessly after Desktop restarts.
     */
    private suspend fun tryRefreshComputerFromCloud(computer: PairedComputer): PairedComputer? {
        val cloudApi = api ?: return null
        var session = store.session.value
        if (!session.isSignedIn) return null

        val nowSec = System.currentTimeMillis() / 1000L
        if (session.expiresAtEpochSec in 1L..(nowSec + 60L) && session.refreshToken.isNotBlank()) {
            val refreshed = runCatching { cloudApi.refreshSession(session.refreshToken) }.getOrNull()
            if (refreshed != null && refreshed.isSignedIn) {
                store.saveSession(refreshed)
                session = refreshed
            }
        }

        val devices = runCatching {
            cloudApi.fetchRemoteDevices(session.accessToken, session.userId)
        }.getOrNull() ?: return null

        val matched = devices.firstOrNull { d ->
            computer.deviceId.isNotBlank() && d.deviceId == computer.deviceId
        } ?: devices.firstOrNull { d ->
            d.deviceName.isNotBlank() && d.deviceName.equals(computer.name, ignoreCase = true)
        } ?: return null

        val freshUrls = buildList {
            if (matched.tunnelUrl.isNotBlank()) add(matched.tunnelUrl.trim().trimEnd('/'))
            matched.urls.map { it.trim().trimEnd('/') }.filter { it.isNotEmpty() }.forEach(::add)
        }.filterNot(::isLoopbackUrl).distinct()

        if (freshUrls.isEmpty()) return null
        val merged = (freshUrls + computer.urls).distinct()
        if (merged == computer.urls && computer.activeUrl == freshUrls.first() && computer.deviceId == matched.deviceId) {
            return null
        }

        val updated = computer.copy(
            deviceId = matched.deviceId.ifBlank { computer.deviceId },
            activeUrl = freshUrls.first(),
            urls = merged,
        )
        store.upsertPairedComputer(updated)
        _activeComputer.value = updated
        return updated
    }

    private fun startConnectionLoop(computerId: String) {
        connectionJob = scope.launch {
            var attempt = 0
            val backoffs = longArrayOf(1_500L, 3_000L, 5_000L, 10_000L, 20_000L)
            while (true) {
                var computer = store.pairedComputers.value.firstOrNull { it.id == computerId } ?: break
                _activeComputer.value = computer
                _connectionState.value = if (attempt == 0) RemoteConnectionState.CONNECTING else RemoteConnectionState.RECONNECTING
                try {
                    val (reachableUrl, info) = try {
                        client.connectExisting(computer)
                    } catch (firstErr: Throwable) {
                        if (firstErr is CancellationException) throw firstErr
                        if (firstErr is RemoteCliException && (firstErr.statusCode == 401 || firstErr.statusCode == 403)) {
                            throw firstErr
                        }
                        // Stored Cloudflare Quick Tunnel URL may have rotated after Desktop restarted;
                        // check Openmi Cloud for a fresh URL before giving up this attempt.
                        val refreshed = tryRefreshComputerFromCloud(computer)
                        if (refreshed != null) {
                            computer = refreshed
                            client.connectExisting(computer)
                        } else {
                            throw firstErr
                        }
                    }
                    attempt = 0
                    val updatedUrls = (listOf(reachableUrl) + computer.urls + info.urls.filterNot(::isLoopbackUrl)).distinct()
                    val updatedPc = computer.copy(
                        deviceId = info.deviceId?.takeIf { it.isNotBlank() } ?: computer.deviceId,
                        activeUrl = reachableUrl,
                        urls = updatedUrls,
                        serverVersion = info.version,
                        lastConnectedAtMs = System.currentTimeMillis(),
                    )
                    store.upsertPairedComputer(updatedPc)
                    _activeComputer.value = updatedPc
                    _serverInfo.value = info
                    _connectionError.value = null
                    _connectionState.value = RemoteConnectionState.CONNECTED

                    // Hydrate full remote state in parallel
                    hydrateAll(updatedPc)

                    // Subscribe to live SSE events (blocks until disconnected or cancelled)
                    client.streamEvents(
                        baseUrl = updatedPc.activeUrl,
                        token = updatedPc.sessionToken,
                        onCallCreated = { activeSseCall = it },
                        onConnected = {
                            _connectionState.value = RemoteConnectionState.CONNECTED
                            _connectionError.value = null
                        },
                        onEvent = { ev -> handleSseEvent(ev) },
                    )
                } catch (ce: CancellationException) {
                    throw ce
                } catch (e: RemoteCliException) {
                    Log.w(TAG, "Remote CLI error (${e.statusCode}): ${e.message}")
                    _connectionError.value = e.message
                    if (e.statusCode == 401 || e.statusCode == 403) {
                        _connectionState.value = RemoteConnectionState.ERROR
                        break
                    }
                    _connectionState.value = RemoteConnectionState.RECONNECTING
                } catch (t: Throwable) {
                    Log.w(TAG, "Remote CLI connection dropped: ${t.message}")
                    _connectionError.value = t.message ?: "Connection lost"
                    _connectionState.value = RemoteConnectionState.RECONNECTING
                } finally {
                    activeSseCall = null
                }

                val waitMs = backoffs[attempt.coerceAtMost(backoffs.lastIndex)]
                attempt++
                delay(waitMs)
            }
        }
    }

    private suspend fun hydrateAll(pc: PairedComputer) = coroutineScope {
        val initialDir = _activeDirectory.value.ifBlank { pc.lastDirectory }
        val locDeferred = async { runCatching { client.getLocation(pc.activeUrl, pc.sessionToken, initialDir.ifBlank { null }) }.getOrNull() }
        val projectsDeferred = async { runCatching { client.listProjects(pc.activeUrl, pc.sessionToken) }.getOrDefault(emptyList()) }
        val sessionsDeferred = async { runCatching { client.listSessions(pc.activeUrl, pc.sessionToken) }.getOrDefault(emptyList()) }

        val loc = locDeferred.await()
        val resolvedDir = loc?.directory?.takeIf { it.isNotBlank() } ?: initialDir
        if (resolvedDir.isNotBlank() && resolvedDir != _activeDirectory.value) {
            _activeDirectory.value = resolvedDir
            persistLastDirectory(pc.id, resolvedDir)
        }
        val projectsList = projectsDeferred.await()
        _projects.value = projectsList

        val sessionsList = sessionsDeferred.await()
        _sessions.value = sessionsList

        val targetDir = _activeDirectory.value.ifBlank { null }
        val permsDef = async { runCatching { client.listPermissions(pc.activeUrl, pc.sessionToken, targetDir) }.getOrDefault(emptyList()) }
        val formsDef = async { runCatching { client.listForms(pc.activeUrl, pc.sessionToken, targetDir) }.getOrDefault(emptyList()) }
        val modelsDef = async { runCatching { client.listModels(pc.activeUrl, pc.sessionToken, targetDir) }.getOrDefault(emptyList()) }
        val agentsDef = async { runCatching { client.listAgents(pc.activeUrl, pc.sessionToken, targetDir) }.getOrDefault(emptyList()) }
        val cmdsDef = async { runCatching { client.listCommands(pc.activeUrl, pc.sessionToken, targetDir) }.getOrDefault(emptyList()) }
        val mcpDef = async { runCatching { client.listMcpServers(pc.activeUrl, pc.sessionToken, targetDir) }.getOrDefault(emptyList()) }
        val skillsDef = async { runCatching { client.listSkills(pc.activeUrl, pc.sessionToken, targetDir) }.getOrDefault(emptyList()) }
        val ptysDef = async { runCatching { client.listPtys(pc.activeUrl, pc.sessionToken, targetDir) }.getOrDefault(emptyList()) }
        val filesDef = async { runCatching { client.listFiles(pc.activeUrl, pc.sessionToken, targetDir, _currentSubPath.value.ifBlank { null }) }.getOrDefault(emptyList()) }
        val vcsDef = async { runCatching { client.getVcsInfo(pc.activeUrl, pc.sessionToken, targetDir) }.getOrNull() }
        val vcsStatusDef = async { runCatching { client.getVcsStatus(pc.activeUrl, pc.sessionToken, targetDir) }.getOrDefault(emptyList()) }

        _pendingPermissions.value = permsDef.await()
        _pendingForms.value = formsDef.await()
        _models.value = modelsDef.await().filter { it.enabled }
        _agents.value = agentsDef.await().filter { !it.hidden }
        _commands.value = cmdsDef.await()
        _mcpServers.value = mcpDef.await()
        _skills.value = skillsDef.await()
        _ptys.value = ptysDef.await()
        _files.value = filesDef.await()
        _vcsInfo.value = vcsDef.await()
        _vcsStatus.value = vcsStatusDef.await()

        val currentSid = _activeSessionId.value
        val chosen = sessionsList.firstOrNull { it.id == currentSid } ?: sessionsList.firstOrNull()
        if (chosen != null) {
            _activeSessionId.value = chosen.id
            _isSessionBusy.value = chosen.isBusy
            loadMessagesForSession(pc, chosen.id)
        }
    }

    private fun persistLastDirectory(computerId: String, dir: String) {
        val current = store.pairedComputers.value.firstOrNull { it.id == computerId } ?: return
        if (current.lastDirectory == dir) return
        val updated = current.copy(lastDirectory = dir)
        store.upsertPairedComputer(updated)
        if (_activeComputer.value?.id == computerId) {
            _activeComputer.value = updated
        }
    }

    // ==================== SSE Event Handling ====================

    private fun handleSseEvent(event: RemoteSseEvent) {
        val data = event.data
        val pcName = _activeComputer.value?.name ?: "PC"
        when (event.type) {
            "session.created" -> {
                refreshSessionsAsync()
            }
            "session.renamed" -> {
                val sid = data["sessionID"]?.jsonPrimitive?.contentOrNull ?: return
                val title = data["title"]?.jsonPrimitive?.contentOrNull ?: return
                _sessions.value = _sessions.value.map { if (it.id == sid) it.copy(title = title) else it }
            }
            "session.deleted" -> {
                val sid = data["sessionID"]?.jsonPrimitive?.contentOrNull ?: return
                _sessions.value = _sessions.value.filterNot { it.id == sid }
                if (_activeSessionId.value == sid) {
                    val next = _sessions.value.firstOrNull()
                    _activeSessionId.value = next?.id
                    if (next != null) {
                        selectSession(next.id)
                    } else {
                        _messages.value = emptyList()
                    }
                }
            }
            "session.status" -> {
                val sid = data["sessionID"]?.jsonPrimitive?.contentOrNull ?: return
                val statusType = data["status"]?.jsonObject?.get("type")?.jsonPrimitive?.contentOrNull
                val busy = statusType == "busy" || statusType == "retry"
                _sessions.value = _sessions.value.map { if (it.id == sid) it.copy(isBusy = busy) else it }
                if (sid == _activeSessionId.value) {
                    _isSessionBusy.value = busy
                }
            }
            "session.execution.started" -> {
                val sid = data["sessionID"]?.jsonPrimitive?.contentOrNull ?: return
                _sessions.value = _sessions.value.map { if (it.id == sid) it.copy(isBusy = true) else it }
                if (sid == _activeSessionId.value) {
                    _isSessionBusy.value = true
                }
            }
            "session.execution.succeeded", "session.execution.failed", "session.execution.interrupted" -> {
                val sid = data["sessionID"]?.jsonPrimitive?.contentOrNull ?: return
                val isError = event.type == "session.execution.failed"
                _sessions.value = _sessions.value.map { if (it.id == sid) it.copy(isBusy = false) else it }
                if (sid == _activeSessionId.value) {
                    _isSessionBusy.value = false
                    _messages.value = _messages.value.map { if (it.isStreaming) it.copy(isStreaming = false) else it }
                    refreshActiveMessagesAsync()
                }
                if (!appInForeground) {
                    val title = _sessions.value.firstOrNull { it.id == sid }?.displayTitle ?: "Session"
                    notifySessionFinished(pcName, title, isError)
                }
            }
            "session.inbox.delivered" -> {
                val sid = data["sessionID"]?.jsonPrimitive?.contentOrNull ?: return
                if (sid == _activeSessionId.value) {
                    refreshActiveMessagesAsync()
                }
            }
            "session.step.started" -> {
                val sid = data["sessionID"]?.jsonPrimitive?.contentOrNull ?: return
                if (sid != _activeSessionId.value) return
                val msgId = data["assistantMessageID"]?.jsonPrimitive?.contentOrNull ?: return
                val agent = data["agent"]?.jsonPrimitive?.contentOrNull
                val modelObj = data["model"]?.jsonObject
                val modelRef = modelObj?.let {
                    val mid = it["id"]?.jsonPrimitive?.contentOrNull
                    val pid = it["providerID"]?.jsonPrimitive?.contentOrNull
                    if (mid != null && pid != null) RemoteModelRef(pid, mid, it["variant"]?.jsonPrimitive?.contentOrNull) else null
                }
                upsertAssistantMessage(msgId) { existing ->
                    (existing ?: RemoteChatMessage(
                        id = msgId,
                        type = "assistant",
                        agent = agent,
                        model = modelRef,
                        createdMs = System.currentTimeMillis(),
                    )).copy(isStreaming = true, agent = agent ?: existing?.agent, model = modelRef ?: existing?.model)
                }
            }
            "session.text.delta" -> {
                val sid = data["sessionID"]?.jsonPrimitive?.contentOrNull ?: return
                if (sid != _activeSessionId.value) return
                val msgId = data["assistantMessageID"]?.jsonPrimitive?.contentOrNull ?: return
                val ordinal = data["ordinal"]?.jsonPrimitive?.intOrNull ?: 0
                val delta = data["delta"]?.jsonPrimitive?.contentOrNull ?: return
                upsertAssistantMessage(msgId) { existing ->
                    val base = existing ?: RemoteChatMessage(id = msgId, type = "assistant", isStreaming = true)
                    val parts = base.parts.toMutableList()
                    val idx = parts.indexOfFirst { it is RemoteMessagePart.Text && it.ordinal == ordinal }
                    if (idx >= 0) {
                        val cur = parts[idx] as RemoteMessagePart.Text
                        parts[idx] = cur.copy(text = cur.text + delta)
                    } else {
                        parts.add(RemoteMessagePart.Text(ordinal, delta))
                    }
                    base.copy(parts = parts, isStreaming = true)
                }
            }
            "session.text.ended" -> {
                val sid = data["sessionID"]?.jsonPrimitive?.contentOrNull ?: return
                if (sid != _activeSessionId.value) return
                val msgId = data["assistantMessageID"]?.jsonPrimitive?.contentOrNull ?: return
                val ordinal = data["ordinal"]?.jsonPrimitive?.intOrNull ?: 0
                val fullText = data["text"]?.jsonPrimitive?.contentOrNull ?: return
                upsertAssistantMessage(msgId) { existing ->
                    val base = existing ?: RemoteChatMessage(id = msgId, type = "assistant", isStreaming = true)
                    val parts = base.parts.toMutableList()
                    val idx = parts.indexOfFirst { it is RemoteMessagePart.Text && it.ordinal == ordinal }
                    if (idx >= 0) parts[idx] = RemoteMessagePart.Text(ordinal, fullText)
                    else parts.add(RemoteMessagePart.Text(ordinal, fullText))
                    base.copy(parts = parts)
                }
            }
            "session.reasoning.delta" -> {
                val sid = data["sessionID"]?.jsonPrimitive?.contentOrNull ?: return
                if (sid != _activeSessionId.value) return
                val msgId = data["assistantMessageID"]?.jsonPrimitive?.contentOrNull ?: return
                val ordinal = data["ordinal"]?.jsonPrimitive?.intOrNull ?: 0
                val delta = data["delta"]?.jsonPrimitive?.contentOrNull ?: return
                upsertAssistantMessage(msgId) { existing ->
                    val base = existing ?: RemoteChatMessage(id = msgId, type = "assistant", isStreaming = true)
                    val parts = base.parts.toMutableList()
                    val idx = parts.indexOfFirst { it is RemoteMessagePart.Reasoning && it.ordinal == ordinal }
                    if (idx >= 0) {
                        val cur = parts[idx] as RemoteMessagePart.Reasoning
                        parts[idx] = cur.copy(text = cur.text + delta)
                    } else {
                        parts.add(RemoteMessagePart.Reasoning(ordinal, delta))
                    }
                    base.copy(parts = parts, isStreaming = true)
                }
            }
            "session.reasoning.ended" -> {
                val sid = data["sessionID"]?.jsonPrimitive?.contentOrNull ?: return
                if (sid != _activeSessionId.value) return
                val msgId = data["assistantMessageID"]?.jsonPrimitive?.contentOrNull ?: return
                val ordinal = data["ordinal"]?.jsonPrimitive?.intOrNull ?: 0
                val fullText = data["text"]?.jsonPrimitive?.contentOrNull ?: return
                upsertAssistantMessage(msgId) { existing ->
                    val base = existing ?: RemoteChatMessage(id = msgId, type = "assistant", isStreaming = true)
                    val parts = base.parts.toMutableList()
                    val idx = parts.indexOfFirst { it is RemoteMessagePart.Reasoning && it.ordinal == ordinal }
                    if (idx >= 0) parts[idx] = RemoteMessagePart.Reasoning(ordinal, fullText)
                    else parts.add(RemoteMessagePart.Reasoning(ordinal, fullText))
                    base.copy(parts = parts)
                }
            }
            "session.tool.input.started" -> {
                val sid = data["sessionID"]?.jsonPrimitive?.contentOrNull ?: return
                if (sid != _activeSessionId.value) return
                val msgId = data["assistantMessageID"]?.jsonPrimitive?.contentOrNull ?: return
                val toolId = data["id"]?.jsonPrimitive?.contentOrNull ?: return
                val name = data["name"]?.jsonPrimitive?.contentOrNull ?: "tool"
                upsertToolPart(msgId, toolId) { cur ->
                    (cur ?: RemoteMessagePart.ToolCall(id = toolId, name = name, status = "streaming"))
                        .copy(name = name, status = "streaming")
                }
            }
            "session.tool.called" -> {
                val sid = data["sessionID"]?.jsonPrimitive?.contentOrNull ?: return
                if (sid != _activeSessionId.value) return
                val msgId = data["assistantMessageID"]?.jsonPrimitive?.contentOrNull ?: return
                val toolId = data["id"]?.jsonPrimitive?.contentOrNull ?: return
                val inputSummary = client.formatToolInputSummary(data["input"])
                upsertToolPart(msgId, toolId) { cur ->
                    (cur ?: RemoteMessagePart.ToolCall(id = toolId, name = "tool", status = "running"))
                        .copy(status = "running", inputSummary = inputSummary.ifBlank { cur?.inputSummary.orEmpty() })
                }
            }
            "session.tool.success" -> {
                val sid = data["sessionID"]?.jsonPrimitive?.contentOrNull ?: return
                if (sid != _activeSessionId.value) return
                val msgId = data["assistantMessageID"]?.jsonPrimitive?.contentOrNull ?: return
                val toolId = data["id"]?.jsonPrimitive?.contentOrNull ?: return
                val output = client.extractToolContentText(data["content"])
                upsertToolPart(msgId, toolId) { cur ->
                    (cur ?: RemoteMessagePart.ToolCall(id = toolId, name = "tool", status = "completed"))
                        .copy(status = "completed", outputSummary = output)
                }
            }
            "session.tool.failed" -> {
                val sid = data["sessionID"]?.jsonPrimitive?.contentOrNull ?: return
                if (sid != _activeSessionId.value) return
                val msgId = data["assistantMessageID"]?.jsonPrimitive?.contentOrNull ?: return
                val toolId = data["id"]?.jsonPrimitive?.contentOrNull ?: return
                val err = client.extractErrorMessage(data["error"]) ?: "Tool failed"
                upsertToolPart(msgId, toolId) { cur ->
                    (cur ?: RemoteMessagePart.ToolCall(id = toolId, name = "tool", status = "error"))
                        .copy(status = "error", errorMessage = err)
                }
            }
            "session.step.ended" -> {
                val sid = data["sessionID"]?.jsonPrimitive?.contentOrNull ?: return
                if (sid != _activeSessionId.value) return
                val msgId = data["assistantMessageID"]?.jsonPrimitive?.contentOrNull ?: return
                val cost = data["cost"]?.jsonPrimitive?.doubleOrNull
                val tokens = data["tokens"]?.jsonObject
                upsertAssistantMessage(msgId) { existing ->
                    (existing ?: RemoteChatMessage(id = msgId, type = "assistant")).copy(
                        isStreaming = false,
                        costUsd = cost ?: existing?.costUsd,
                        inputTokens = tokens?.get("input")?.jsonPrimitive?.longOrNull ?: existing?.inputTokens,
                        outputTokens = tokens?.get("output")?.jsonPrimitive?.longOrNull ?: existing?.outputTokens,
                    )
                }
            }
            "session.step.failed" -> {
                val sid = data["sessionID"]?.jsonPrimitive?.contentOrNull ?: return
                if (sid != _activeSessionId.value) return
                val msgId = data["assistantMessageID"]?.jsonPrimitive?.contentOrNull ?: return
                val err = client.extractErrorMessage(data["error"]) ?: "Step failed"
                upsertAssistantMessage(msgId) { existing ->
                    (existing ?: RemoteChatMessage(id = msgId, type = "assistant")).copy(
                        isStreaming = false,
                        error = err,
                    )
                }
            }
            "permission.asked" -> {
                val req = client.parsePermissionRequest(data) ?: return
                if (_pendingPermissions.value.none { it.id == req.id }) {
                    _pendingPermissions.value = _pendingPermissions.value + req
                    notifyApprovalNeeded(
                        pcName,
                        req.action,
                        req.resources.firstOrNull() ?: req.message ?: req.action,
                    )
                }
            }
            "permission.replied" -> {
                val reqId = data["requestID"]?.jsonPrimitive?.contentOrNull ?: return
                _pendingPermissions.value = _pendingPermissions.value.filterNot { it.id == reqId }
            }
            "form.created" -> {
                val formObj = data["form"]?.jsonObject ?: data
                val form = client.parseFormInfo(formObj) ?: return
                if (_pendingForms.value.none { it.id == form.id }) {
                    _pendingForms.value = _pendingForms.value + form
                    notifyQuestionNeeded(pcName, form.title)
                }
            }
            "form.replied", "form.cancelled" -> {
                val formId = data["id"]?.jsonPrimitive?.contentOrNull ?: return
                _pendingForms.value = _pendingForms.value.filterNot { it.id == formId }
            }
            "pty.created", "pty.updated", "pty.exited", "pty.deleted" -> {
                refreshPtysAsync()
            }
            "mcp.status.changed" -> {
                refreshMcpAsync()
            }
            "vcs.branch.updated" -> {
                refreshVcsAsync()
            }
        }
    }

    private fun upsertAssistantMessage(
        messageId: String,
        transform: (RemoteChatMessage?) -> RemoteChatMessage,
    ) {
        val current = _messages.value
        val idx = current.indexOfFirst { it.id == messageId }
        val updated = if (idx >= 0) {
            current.toMutableList().apply { this[idx] = transform(this[idx]) }
        } else {
            current + transform(null)
        }
        _messages.value = updated
    }

    private fun upsertToolPart(
        messageId: String,
        toolId: String,
        transform: (RemoteMessagePart.ToolCall?) -> RemoteMessagePart.ToolCall,
    ) {
        upsertAssistantMessage(messageId) { existing ->
            val base = existing ?: RemoteChatMessage(id = messageId, type = "assistant", isStreaming = true)
            val parts = base.parts.toMutableList()
            val idx = parts.indexOfFirst { it is RemoteMessagePart.ToolCall && it.id == toolId }
            if (idx >= 0) {
                parts[idx] = transform(parts[idx] as RemoteMessagePart.ToolCall)
            } else {
                parts.add(transform(null))
            }
            base.copy(parts = parts, isStreaming = true)
        }
    }

    // ==================== Chat & Session Actions ====================

    fun selectSession(sessionId: String) {
        val pc = _activeComputer.value ?: return
        _activeSessionId.value = sessionId
        val sess = _sessions.value.firstOrNull { it.id == sessionId }
        _isSessionBusy.value = sess?.isBusy == true
        if (sess != null && sess.directory.isNotBlank() && sess.directory != _activeDirectory.value) {
            switchDirectory(sess.directory)
        }
        scope.launch {
            loadMessagesForSession(pc, sessionId)
        }
    }

    private suspend fun loadMessagesForSession(pc: PairedComputer, sessionId: String) {
        _isLoadingMessages.value = true
        try {
            val loaded = client.listMessages(pc.activeUrl, pc.sessionToken, sessionId)
            if (_activeSessionId.value == sessionId) {
                _messages.value = loaded
            }
        } catch (t: Throwable) {
            Log.w(TAG, "Failed to load remote messages: ${t.message}")
        } finally {
            _isLoadingMessages.value = false
        }
    }

    suspend fun createNewSession(directory: String? = null, title: String? = null): Result<RemoteSessionInfo> = runCatching {
        val pc = _activeComputer.value ?: error("Not connected to a computer")
        val targetDir = directory?.takeIf { it.isNotBlank() } ?: _activeDirectory.value.ifBlank { null }
        val created = client.createSession(pc.activeUrl, pc.sessionToken, directory = targetDir, title = title)
        _sessions.value = listOf(created) + _sessions.value.filterNot { it.id == created.id }
        _activeSessionId.value = created.id
        _messages.value = emptyList()
        _isSessionBusy.value = false
        created
    }

    suspend fun deleteSession(sessionId: String): Result<Unit> = runCatching {
        val pc = _activeComputer.value ?: error("Not connected to a computer")
        client.deleteSession(pc.activeUrl, pc.sessionToken, sessionId)
        _sessions.value = _sessions.value.filterNot { it.id == sessionId }
        if (_activeSessionId.value == sessionId) {
            val next = _sessions.value.firstOrNull()
            _activeSessionId.value = next?.id
            if (next != null) loadMessagesForSession(pc, next.id) else _messages.value = emptyList()
        }
    }

    suspend fun sendPrompt(
        text: String,
        attachments: List<Pair<String, String>> = emptyList(),
    ): Result<Unit> = runCatching {
        val pc = _activeComputer.value ?: error("Not connected to a computer")
        val clean = text.trim()
        require(clean.isNotEmpty() || attachments.isNotEmpty()) { "Prompt cannot be empty" }

        val sessionId = _activeSessionId.value ?: createNewSession().getOrThrow().id

        // Support `/command args` dispatched directly to the PC's registered slash commands!
        if (clean.startsWith("/") && attachments.isEmpty()) {
            val cmdName = clean.removePrefix("/").substringBefore(' ').trim()
            val args = clean.removePrefix("/").substringAfter(' ', "").trim()
            val matched = _commands.value.firstOrNull { it.name.equals(cmdName, ignoreCase = true) }
            if (matched != null) {
                _isSessionBusy.value = true
                client.runSessionCommand(pc.activeUrl, pc.sessionToken, sessionId, matched.name, args)
                return@runCatching
            }
        }

        // Optimistically show user message while server processes
        val optimisticId = "pending_${System.currentTimeMillis()}"
        _messages.value = _messages.value + RemoteChatMessage(
            id = optimisticId,
            type = "user",
            text = clean,
            createdMs = System.currentTimeMillis(),
        )
        _isSessionBusy.value = true
        client.sendPrompt(pc.activeUrl, pc.sessionToken, sessionId, clean, attachments)
    }

    suspend fun interruptActiveSession(): Result<Unit> = runCatching {
        val pc = _activeComputer.value ?: error("Not connected to a computer")
        val sid = _activeSessionId.value ?: return@runCatching
        client.interruptSession(pc.activeUrl, pc.sessionToken, sid)
        _isSessionBusy.value = false
    }

    suspend fun switchSessionModel(model: RemoteModelInfo, variant: String? = null): Result<Unit> = runCatching {
        val pc = _activeComputer.value ?: error("Not connected to a computer")
        val sid = _activeSessionId.value ?: createNewSession().getOrThrow().id
        val ref = RemoteModelRef(providerId = model.providerId, id = model.id, variant = variant)
        client.switchSessionModel(pc.activeUrl, pc.sessionToken, sid, ref)
        _sessions.value = _sessions.value.map { if (it.id == sid) it.copy(model = ref) else it }
    }

    suspend fun switchSessionAgent(agentId: String): Result<Unit> = runCatching {
        val pc = _activeComputer.value ?: error("Not connected to a computer")
        val sid = _activeSessionId.value ?: createNewSession().getOrThrow().id
        client.switchSessionAgent(pc.activeUrl, pc.sessionToken, sid, agentId)
        _sessions.value = _sessions.value.map { if (it.id == sid) it.copy(agent = agentId) else it }
    }

    fun switchDirectory(directory: String) {
        val pc = _activeComputer.value ?: return
        val clean = directory.trim()
        if (clean.isEmpty()) return
        _activeDirectory.value = clean
        _currentSubPath.value = ""
        persistLastDirectory(pc.id, clean)
        scope.launch {
            runCatching {
                _files.value = client.listFiles(pc.activeUrl, pc.sessionToken, clean, null)
                _vcsInfo.value = client.getVcsInfo(pc.activeUrl, pc.sessionToken, clean)
                _vcsStatus.value = client.getVcsStatus(pc.activeUrl, pc.sessionToken, clean)
                _vcsDiff.value = emptyList()
                _commands.value = client.listCommands(pc.activeUrl, pc.sessionToken, clean)
                _mcpServers.value = client.listMcpServers(pc.activeUrl, pc.sessionToken, clean)
                _skills.value = client.listSkills(pc.activeUrl, pc.sessionToken, clean)
                _ptys.value = client.listPtys(pc.activeUrl, pc.sessionToken, clean)
            }
        }
    }

    // ==================== Permissions & Forms ====================

    suspend fun replyPermission(
        request: RemotePermissionRequest,
        decision: String, // once | always | reject
        message: String? = null,
    ): Result<Unit> = runCatching {
        val pc = _activeComputer.value ?: error("Not connected to a computer")
        client.replyPermission(pc.activeUrl, pc.sessionToken, request.sessionId, request.id, decision, message)
        _pendingPermissions.value = _pendingPermissions.value.filterNot { it.id == request.id }
    }

    suspend fun replyForm(form: RemoteFormInfo, answer: JsonObject): Result<Unit> = runCatching {
        val pc = _activeComputer.value ?: error("Not connected to a computer")
        client.replyForm(pc.activeUrl, pc.sessionToken, form.sessionId, form.id, answer)
        _pendingForms.value = _pendingForms.value.filterNot { it.id == form.id }
    }

    suspend fun cancelForm(form: RemoteFormInfo): Result<Unit> = runCatching {
        val pc = _activeComputer.value ?: error("Not connected to a computer")
        client.cancelForm(pc.activeUrl, pc.sessionToken, form.sessionId, form.id)
        _pendingForms.value = _pendingForms.value.filterNot { it.id == form.id }
    }

    // ==================== MCP, Files, VCS & PTY ====================

    suspend fun toggleMcpServer(server: RemoteMcpServer): Result<Unit> = runCatching {
        val pc = _activeComputer.value ?: error("Not connected to a computer")
        val dir = _activeDirectory.value.ifBlank { null }
        if (server.isConnected) {
            client.disconnectMcpServer(pc.activeUrl, pc.sessionToken, server.name, dir)
        } else {
            client.connectMcpServer(pc.activeUrl, pc.sessionToken, server.name, dir)
        }
        _mcpServers.value = client.listMcpServers(pc.activeUrl, pc.sessionToken, dir)
    }

    fun browseFiles(subPath: String = "") {
        val pc = _activeComputer.value ?: return
        _currentSubPath.value = subPath
        scope.launch {
            _isLoadingFiles.value = true
            try {
                _files.value = client.listFiles(
                    pc.activeUrl,
                    pc.sessionToken,
                    _activeDirectory.value.ifBlank { null },
                    subPath.ifBlank { null },
                )
            } catch (t: Throwable) {
                Log.w(TAG, "Failed to list remote files: ${t.message}")
            } finally {
                _isLoadingFiles.value = false
            }
        }
    }

    suspend fun findFiles(query: String): Result<List<RemoteFileEntry>> = runCatching {
        val pc = _activeComputer.value ?: error("Not connected")
        client.findFiles(pc.activeUrl, pc.sessionToken, _activeDirectory.value.ifBlank { null }, query)
    }

    suspend fun readFile(relativePath: String): Result<String> = runCatching {
        val pc = _activeComputer.value ?: error("Not connected")
        client.readFileText(pc.activeUrl, pc.sessionToken, _activeDirectory.value.ifBlank { null }, relativePath)
    }

    suspend fun writeFile(relativePath: String, content: String): Result<Unit> = runCatching {
        val pc = _activeComputer.value ?: error("Not connected")
        client.writeFileText(pc.activeUrl, pc.sessionToken, _activeDirectory.value.ifBlank { null }, relativePath, content)
    }

    fun refreshVcs(includeDiff: Boolean = false) {
        val pc = _activeComputer.value ?: return
        val dir = _activeDirectory.value.ifBlank { null }
        scope.launch {
            runCatching {
                _vcsInfo.value = client.getVcsInfo(pc.activeUrl, pc.sessionToken, dir)
                _vcsStatus.value = client.getVcsStatus(pc.activeUrl, pc.sessionToken, dir)
                if (includeDiff) {
                    _vcsDiff.value = client.getVcsDiff(pc.activeUrl, pc.sessionToken, dir, "working")
                }
            }
        }
    }

    suspend fun loadVcsDiff(mode: String = "working"): Result<List<RemoteFileDiff>> = runCatching {
        val pc = _activeComputer.value ?: error("Not connected")
        val diff = client.getVcsDiff(pc.activeUrl, pc.sessionToken, _activeDirectory.value.ifBlank { null }, mode)
        _vcsDiff.value = diff
        diff
    }

    suspend fun createPty(title: String? = null): Result<RemotePtyInfo> = runCatching {
        val pc = _activeComputer.value ?: error("Not connected")
        val created = client.createPty(pc.activeUrl, pc.sessionToken, _activeDirectory.value.ifBlank { null }, title)
        _ptys.value = _ptys.value + created
        created
    }

    suspend fun removePty(ptyId: String): Result<Unit> = runCatching {
        val pc = _activeComputer.value ?: error("Not connected")
        client.removePty(pc.activeUrl, pc.sessionToken, ptyId, _activeDirectory.value.ifBlank { null })
        _ptys.value = _ptys.value.filterNot { it.id == ptyId }
    }

    fun resizePtyAsync(ptyId: String, cols: Int, rows: Int) {
        val pc = _activeComputer.value ?: return
        scope.launch {
            runCatching {
                client.resizePty(pc.activeUrl, pc.sessionToken, ptyId, _activeDirectory.value.ifBlank { null }, cols, rows)
            }
        }
    }

    fun openPtyWebSocket(ptyId: String, cursor: Long? = null, listener: WebSocketListener): WebSocket? {
        val pc = _activeComputer.value ?: return null
        return client.openPtyWebSocket(
            baseUrl = pc.activeUrl,
            token = pc.sessionToken,
            ptyId = ptyId,
            directory = _activeDirectory.value.ifBlank { null },
            cursor = cursor,
            listener = listener,
        )
    }

    fun refreshAllAsync() {
        val pc = _activeComputer.value ?: return
        scope.launch { runCatching { hydrateAll(pc) } }
    }

    private fun refreshSessionsAsync() {
        val pc = _activeComputer.value ?: return
        scope.launch {
            runCatching {
                _sessions.value = client.listSessions(pc.activeUrl, pc.sessionToken)
            }
        }
    }

    private fun refreshActiveMessagesAsync() {
        val pc = _activeComputer.value ?: return
        val sid = _activeSessionId.value ?: return
        scope.launch { loadMessagesForSession(pc, sid) }
    }

    private fun refreshPtysAsync() {
        val pc = _activeComputer.value ?: return
        scope.launch {
            runCatching {
                _ptys.value = client.listPtys(pc.activeUrl, pc.sessionToken, _activeDirectory.value.ifBlank { null })
            }
        }
    }

    private fun refreshMcpAsync() {
        val pc = _activeComputer.value ?: return
        scope.launch {
            runCatching {
                _mcpServers.value = client.listMcpServers(pc.activeUrl, pc.sessionToken, _activeDirectory.value.ifBlank { null })
            }
        }
    }

    private fun refreshVcsAsync() {
        refreshVcs(includeDiff = false)
    }

    private fun isLoopbackUrl(url: String): Boolean {
        val host = url.substringAfter("://").substringBefore('/').substringBefore(':').lowercase()
        return host == "localhost" || host == "127.0.0.1" || host == "[::1]" || host == "::1" || host.endsWith(".localhost")
    }

    companion object {
        private const val TAG = "RemoteCliController"
    }
}
