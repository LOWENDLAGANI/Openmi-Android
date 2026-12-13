package com.minetallest.openmi.ui

import android.app.Application
import android.content.Context
import android.net.Uri
import android.os.Build
import android.os.SystemClock
import android.os.VibrationEffect
import android.os.Vibrator
import android.os.VibratorManager
import androidx.compose.material3.SnackbarDuration
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.SnackbarResult
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.minetallest.openmi.OpenmiApp
import com.minetallest.openmi.agent.AgentHooks
import com.minetallest.openmi.agent.OpenmiAgentRunner
import com.minetallest.openmi.agent.RunConfig
import com.minetallest.openmi.agent.SubAgents
import com.minetallest.openmi.agent.ToolExecutionOutput
import com.minetallest.openmi.data.*
import com.minetallest.openmi.termux.BootstrapState
import com.minetallest.openmi.termux.LinuxDistro
import com.minetallest.openmi.termux.OpenmiShellEngine
import com.minetallest.openmi.termux.OpenmiTerminalService
import com.minetallest.openmi.update.AppReleaseInfo
import com.minetallest.openmi.update.UpdateState
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Job
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.longOrNull
import kotlinx.serialization.json.put
import java.io.File
import java.util.UUID
import java.util.concurrent.Executors

enum class MainTab { CHAT, TERMINAL, WORKSPACE, SETTINGS }
enum class OverlayScreen { NONE, PLANS, RECEIPT, ADMIN, ABOUT }
enum class H { LIGHT, MEDIUM, HEAVY, SELECTION, SUCCESS, WARNING, ERROR }

data class PendingCommandApproval(
    val command: String,
    val reason: String,
    val workspacePath: String,
    val deferred: CompletableDeferred<Boolean>,
)

private val HAPTICS = mapOf(
    H.SELECTION to (longArrayOf(0, 30) to intArrayOf(0, 120)),
    H.LIGHT to (longArrayOf(0, 50) to intArrayOf(0, 110)),
    H.MEDIUM to (longArrayOf(0, 43) to intArrayOf(0, 180)),
    H.HEAVY to (longArrayOf(0, 60) to intArrayOf(0, 255)),
    H.SUCCESS to (longArrayOf(0, 35, 65, 21) to intArrayOf(0, 250, 0, 180)),
    H.WARNING to (longArrayOf(0, 30, 40, 30) to intArrayOf(0, 255, 0, 255)),
    H.ERROR to (longArrayOf(0, 27, 45, 50) to intArrayOf(0, 120, 0, 250)),
)

class MainViewModel(application: Application) : AndroidViewModel(application) {
    private val app = application as OpenmiApp
    private val vib: Vibrator? by lazy {
        if (Build.VERSION.SDK_INT >= 31) {
            app.getSystemService(VibratorManager::class.java)?.defaultVibrator
        } else {
            @Suppress("DEPRECATION")
            app.getSystemService(Context.VIBRATOR_SERVICE) as? Vibrator
        }
    }
    private val vibExec = Executors.newSingleThreadExecutor { r -> Thread(r, "openmi-haptic").apply { isDaemon = true } }
    @Volatile
    private var lastVibAt = 0L
    private var toastJob: Job? = null
    val store = app.settingsStore
    val paths = app.paths
    val bootstrap = app.bootstrapManager
    val shellEngine = app.shellEngine
    val toolExecutor = app.toolExecutor
    val api = app.api
    val updater = app.updater

    val settings: StateFlow<AppSettings> = store.settings
    val session: StateFlow<AuthSession> = store.session
    val conversations: StateFlow<List<ChatConversation>> = store.conversations
    val bootstrapState: StateFlow<BootstrapState> = bootstrap.state
    val adminPassphrase: StateFlow<String> = store.adminPassphrase
    val updateState: StateFlow<UpdateState> = updater.state

    val snackbar = SnackbarHostState()

    var currentTab by mutableStateOf(MainTab.CHAT)
    var overlay by mutableStateOf(OverlayScreen.NONE)
    var navShown by mutableStateOf(true)
    var showPaletteMaker by mutableStateOf(false)
    var showHistorySheet by mutableStateOf(false)
    var showModelSheet by mutableStateOf(false)
    var showEffortSheet by mutableStateOf(false)
    var showByokSheet by mutableStateOf(false)
    var showBindAccountSheet by mutableStateOf(false)
    var showLinuxSetup by mutableStateOf(false)
    var showUpdateSheet by mutableStateOf(false)
    var showAccountSheet by mutableStateOf(false)
    var showSearchSheet by mutableStateOf(false)
    var showNotificationsSheet by mutableStateOf(false)
    var showAdminUnlockDialog by mutableStateOf(false)
    var pendingCommandApproval by mutableStateOf<PendingCommandApproval?>(null)
    private val commandApprovalMutex = Mutex()

    suspend fun requestCommandApproval(command: String, reason: String, workspaceDir: File): Boolean =
        commandApprovalMutex.withLock {
            val deferred = CompletableDeferred<Boolean>()
            val request = PendingCommandApproval(
                command = command,
                reason = reason,
                workspacePath = workspaceDir.absolutePath,
                deferred = deferred,
            )
            pendingCommandApproval = request
            haptic(H.WARNING)
            try {
                deferred.await()
            } finally {
                if (pendingCommandApproval === request) {
                    pendingCommandApproval = null
                }
            }
        }

    fun resolveCommandApproval(approved: Boolean) {
        val current = pendingCommandApproval ?: return
        pendingCommandApproval = null
        current.deferred.complete(approved)
    }

    private var logoTapCount = 0
    private var lastLogoTapMs = 0L

    var pendingChatDraft by mutableStateOf("")
    var workspaceRefreshTick by mutableStateOf(0)

    // Auth UI state
    var authBusy by mutableStateOf(false)
    var authError by mutableStateOf<String?>(null)
    var authNotice by mutableStateOf<String?>(null)

    // Account Binding UI state
    var bindAccountBusy by mutableStateOf(false)
    var bindAccountError by mutableStateOf<String?>(null)
    var bindAccountNotice by mutableStateOf<String?>(null)

    // Account, Credits, Models, Plans, Notices, Notifications
    var credits by mutableStateOf(CreditStatus())
        private set
    var models by mutableStateOf<List<ModelInfo>>(defaultFallbackModels())
        private set
    var paymentsOverview by mutableStateOf(PaymentsOverview())
        private set
    var activePaymentIntent by mutableStateOf<PaymentIntentInfo?>(null)
        private set
    var awaitingCheckoutReturn by mutableStateOf(false)
    var selectedPlanDeepLink by mutableStateOf<String?>(null)
    var pendingPostAuthOverlay by mutableStateOf<OverlayScreen?>(null)
        private set
    var pendingPostAuthPlanId by mutableStateOf<String?>(null)
        private set
    var fxRates by mutableStateOf<Map<String, Double>>(CurrencyManager.FALLBACK_RATES_MYR)
        private set
    var fxRatesLive by mutableStateOf(false)
        private set
    private var fxLastFetchMs: Long = 0L
    var receiptUploadBusy by mutableStateOf(false)
        private set
    var receiptCaptchaEnabled by mutableStateOf(false)
        private set
    var userProviders by mutableStateOf<List<UserProviderInfo>>(emptyList())
        private set
    var announcements by mutableStateOf<List<Announcement>>(emptyList())
        private set
    var userNotifications by mutableStateOf<List<AppNotification>>(emptyList())
        private set
    val unreadNotificationsCount: Int get() = userNotifications.count { !it.isRead }
    var isRefreshingAccount by mutableStateOf(false)
        private set

    // Chat state
    var activeConversationId by mutableStateOf("")
        private set
    var isAgentRunning by mutableStateOf(false)
        private set
    var activeTodos by mutableStateOf<List<TodoItem>>(emptyList())
        private set
    var pendingChatAttachments by mutableStateOf<List<ChatAttachment>>(emptyList())
        private set
    var isPreparingAttachment by mutableStateOf(false)
        private set
    private var agentJob: Job? = null

    // Terminal service binding
    private val _terminalService = MutableStateFlow<OpenmiTerminalService?>(null)
    val terminalService: StateFlow<OpenmiTerminalService?> = _terminalService.asStateFlow()

    // Admin Panel state
    var hasAdminAccess by mutableStateOf(false)
        private set
    var adminBackendMissing by mutableStateOf(false)
        private set
    var adminBusy by mutableStateOf(false)
        private set
    var adminDashboard by mutableStateOf<AdminDashboardStats?>(null)
        private set
    var adminUsers by mutableStateOf<List<AdminUserRow>>(emptyList())
        private set
    var adminAppSettings by mutableStateOf<AdminAppSettings?>(null)
        private set
    var adminAnnouncements by mutableStateOf<List<Announcement>>(emptyList())
        private set
    var adminNotifications by mutableStateOf<List<AppNotification>>(emptyList())
        private set
    var adminAuditLogs by mutableStateOf<List<AdminAuditLog>>(emptyList())
        private set
    var selectedUserLedger by mutableStateOf<List<AdminLedgerEntry>>(emptyList())
        private set
    var adminSimWebhookBusy by mutableStateOf(false)
        private set
    var adminSimWebhookResult by mutableStateOf<String?>(null)
        private set

    init {
        bootstrap.checkStatus()
        if (settings.value.activeWorkspacePath.isBlank()) {
            store.updateSettings { it.copy(activeWorkspacePath = paths.projectsDir.absolutePath) }
        }
        ensureActiveConversation()
        refreshFxRates()
        if (session.value.isSignedIn) {
            refreshAccountData()
        }
        if (settings.value.autoCheckUpdates) {
            checkForUpdates(manual = false)
        }
        viewModelScope.launch {
            while (true) {
                delay(60_000L)
                if (session.value.isSignedIn) {
                    runCatching { syncUserNotifications(validAccessToken()) }
                }
            }
        }
    }

    fun checkForUpdates(manual: Boolean = true) {
        viewModelScope.launch {
            val found = updater.checkForUpdates(
                autoDownloadOnWifi = settings.value.autoDownloadOnWifi,
                silent = !manual,
            )
            if (manual) {
                when (val st = updater.state.value) {
                    is UpdateState.ReadyToInstall -> {
                        showUpdateSheet = true
                        showToast("Openmi ${st.release.versionTag} is ready to install")
                    }
                    is UpdateState.Available -> {
                        showUpdateSheet = true
                    }
                    is UpdateState.UpToDate -> {
                        showToast("Openmi v${st.checkedVersion} is up to date")
                    }
                    is UpdateState.Error -> {
                        showToast("Update check failed: ${st.message}")
                    }
                    else -> if (found != null) showUpdateSheet = true
                }
            }
        }
    }

    fun downloadUpdate(release: AppReleaseInfo) {
        viewModelScope.launch {
            updater.downloadRelease(release)
                .onSuccess {
                    haptic(H.SUCCESS)
                    showToast("Update ${release.versionTag} downloaded — tap Install")
                }
                .onFailure { err ->
                    haptic(H.ERROR)
                    showToast(err.message ?: "Download failed")
                }
        }
    }

    fun openPromptInChat(prompt: String, autoSend: Boolean = false) {
        val clean = prompt.trim()
        if (clean.isEmpty()) return
        currentTab = MainTab.CHAT
        overlay = OverlayScreen.NONE
        if (autoSend && !isAgentRunning && session.value.isSignedIn) {
            sendMessage(clean)
        } else {
            pendingChatDraft = if (pendingChatDraft.isBlank()) clean else "$pendingChatDraft\n\n$clean"
        }
    }

    fun handleShortcut(target: String) {
        overlay = OverlayScreen.NONE
        when (target) {
            "new_chat" -> {
                createNewConversation()
                currentTab = MainTab.CHAT
            }
            "terminal" -> {
                currentTab = MainTab.TERMINAL
            }
            "files" -> {
                currentTab = MainTab.WORKSPACE
            }
            "updates" -> {
                currentTab = MainTab.SETTINGS
                checkForUpdates(manual = true)
            }
            else -> currentTab = MainTab.CHAT
        }
    }

    fun importFilesToWorkspace(uris: List<Uri>, targetDir: File = activeWorkspaceDir()) {
        if (uris.isEmpty()) return
        viewModelScope.launch {
            val imported = WorkspaceTransfer.importUrisIntoDir(app, uris, targetDir)
            if (imported.isNotEmpty()) {
                workspaceRefreshTick++
                haptic(H.SUCCESS)
                val label = if (imported.size == 1) imported.first().name else "${imported.size} files"
                showToast("Imported $label into ${targetDir.name}")
            } else {
                showToast("Could not import selected file(s)")
            }
        }
    }

    fun exportWorkspaceToZip(destUri: Uri, sourceDir: File = activeWorkspaceDir()) {
        viewModelScope.launch {
            runCatching { WorkspaceTransfer.exportDirToZip(app, sourceDir, destUri) }
                .onSuccess { count ->
                    haptic(H.SUCCESS)
                    showToast("Backed up $count file(s) from ${sourceDir.name}")
                }
                .onFailure { err ->
                    haptic(H.ERROR)
                    showToast(err.message ?: "Workspace backup failed")
                }
        }
    }

    fun restoreWorkspaceFromZip(zipUri: Uri, targetDir: File = activeWorkspaceDir()) {
        viewModelScope.launch {
            runCatching { WorkspaceTransfer.restoreZipIntoDir(app, zipUri, targetDir) }
                .onSuccess { count ->
                    workspaceRefreshTick++
                    haptic(H.SUCCESS)
                    showToast("Restored $count file(s) into ${targetDir.name}")
                }
                .onFailure { err ->
                    haptic(H.ERROR)
                    showToast(err.message ?: "Restore failed")
                }
        }
    }

    fun haptic(h: H) {
        if (!settings.value.hapticEnabled) return
        val now = SystemClock.elapsedRealtime()
        if ((h == H.SELECTION || h == H.LIGHT) && now - lastVibAt < 40L) return
        lastVibAt = now
        val (t, a) = HAPTICS.getValue(h)
        val buzz = {
            runCatching {
                val v = vib ?: return@runCatching
                if (Build.VERSION.SDK_INT >= 26) {
                    v.vibrate(VibrationEffect.createWaveform(t, a, -1))
                } else {
                    @Suppress("DEPRECATION")
                    v.vibrate(t.sum())
                }
            }
            Unit
        }
        vibExec.execute(buzz)
    }

    fun showToast(msg: String, ms: Long = 3200L, action: String? = null, onAction: () -> Unit = {}) {
        toastJob?.cancel()
        snackbar.currentSnackbarData?.dismiss()
        toastJob = viewModelScope.launch {
            withTimeoutOrNull(ms) {
                if (snackbar.showSnackbar(msg, action, withDismissAction = action == null, duration = SnackbarDuration.Indefinite) == SnackbarResult.ActionPerformed) {
                    onAction()
                }
            }
            snackbar.currentSnackbarData?.dismiss()
        }
    }

    fun onLogoTap() {
        val now = SystemClock.elapsedRealtime()
        if (now - lastLogoTapMs > 2500L) {
            logoTapCount = 0
        }
        lastLogoTapMs = now
        logoTapCount++
        if (logoTapCount >= 10) {
            logoTapCount = 0
            haptic(H.SUCCESS)
            if (hasAdminAccess) {
                loadAdminAll()
                overlay = OverlayScreen.ADMIN
            } else {
                showAdminUnlockDialog = true
            }
        }
    }

    fun back(): Boolean {
        if (showAdminUnlockDialog) { showAdminUnlockDialog = false; return true }
        if (showNotificationsSheet) { showNotificationsSheet = false; return true }
        if (showSearchSheet) { showSearchSheet = false; return true }
        if (showAccountSheet) { showAccountSheet = false; return true }
        if (showUpdateSheet) { showUpdateSheet = false; return true }
        if (showPaletteMaker) { showPaletteMaker = false; return true }
        if (showHistorySheet) { showHistorySheet = false; return true }
        if (showEffortSheet) { showEffortSheet = false; return true }
        if (showModelSheet) { showModelSheet = false; return true }
        if (showByokSheet) { showByokSheet = false; return true }
        if (showBindAccountSheet) { showBindAccountSheet = false; return true }
        if (overlay != OverlayScreen.NONE) { overlay = OverlayScreen.NONE; return true }
        if (currentTab != MainTab.CHAT) { currentTab = MainTab.CHAT; return true }
        return false
    }

    fun attachTerminalService(service: OpenmiTerminalService) {
        _terminalService.value = service
        service.setWakeLock(settings.value.terminalKeepAwake)
        service.ensureDefaultSession()
    }

    fun detachTerminalService() {
        _terminalService.value = null
    }

    // ==================== On-Device Linux Setup ====================

    fun installBootstrap(customUrl: String? = null) {
        installLinux(LinuxDistro.ALPINE, customUrl = customUrl, installDevPack = true)
    }

    fun installLinux(
        distro: LinuxDistro,
        customUrl: String? = null,
        installDevPack: Boolean = true,
    ) {
        viewModelScope.launch {
            val res = bootstrap.installLinux(
                distro = distro,
                customUrl = customUrl,
                installDevPack = installDevPack,
                shellEngine = shellEngine,
            )
            res.onSuccess {
                store.updateSettings {
                    it.copy(
                        linuxSetupCompleted = true,
                        installedLinuxDistro = distro.id,
                    )
                }
                showLinuxSetup = false
                haptic(H.SUCCESS)
                showToast("${distro.displayName} is ready")
                _terminalService.value?.let { svc ->
                    svc.closeAllSessions()
                    svc.createSession(cwd = activeWorkspaceDir().absolutePath)
                }
            }.onFailure { err ->
                haptic(H.ERROR)
                showToast(err.message ?: "Linux setup failed")
            }
        }
    }

    fun skipLinuxSetup() {
        store.updateSettings { it.copy(linuxSetupCompleted = true) }
        showLinuxSetup = false
        bootstrap.useFallbackShell()
        _terminalService.value?.ensureDefaultSession()
    }

    fun openLinuxSetup() {
        showLinuxSetup = true
    }

    fun useFallbackShell() {
        bootstrap.useFallbackShell()
        _terminalService.value?.ensureDefaultSession()
    }

    fun resetBootstrap() {
        viewModelScope.launch {
            bootstrap.resetBootstrap()
            store.updateSettings { it.copy(installedLinuxDistro = "") }
            showToast("Linux environment removed. Reinstall anytime.")
        }
    }

    // ==================== Auth ====================

    fun signIn(email: String, password: String) {
        if (email.isBlank() || password.isBlank()) {
            authError = "Enter both email and password."
            return
        }
        viewModelScope.launch {
            authBusy = true
            authError = null
            authNotice = null
            runCatching { api.signInWithPassword(email, password) }
                .onSuccess { s ->
                    store.saveSession(s)
                    refreshAccountData()
                    consumePostAuthDestination()
                }
                .onFailure { err ->
                    authError = err.message ?: "Sign-in failed."
                }
            authBusy = false
        }
    }

    fun signUp(email: String, password: String) {
        if (email.isBlank() || password.length < 6) {
            authError = "Enter a valid email and password (min 6 characters)."
            return
        }
        viewModelScope.launch {
            authBusy = true
            authError = null
            authNotice = null
            api.signUpWithPassword(email, password)
                .onSuccess { s ->
                    if (s != null && s.isSignedIn) {
                        store.saveSession(s)
                        refreshAccountData()
                        consumePostAuthDestination()
                        showToast("Welcome! 1,000,000 starter tokens ready.")
                    } else {
                        authNotice = "Verification email sent! Confirm your inbox, then sign in to claim your 1,000,000 free starter tokens."
                    }
                }
                .onFailure { err ->
                    authError = err.message ?: "Sign-up failed."
                }
            authBusy = false
        }
    }

    fun oauthUrl(provider: String): String {
        val started = api.buildOAuthAuthorizeUrl(provider)
        store.savePendingOAuth(started.pendingPkce)
        return started.authorizeUrl
    }

    fun handleOAuthCallback(uri: Uri) {
        viewModelScope.launch {
            val wasSignedIn = session.value.isSignedIn
            authBusy = true
            authError = null
            if (wasSignedIn) {
                bindAccountBusy = true
                bindAccountError = null
                bindAccountNotice = null
            }
            val pendingPkce = store.consumePendingOAuth()
            runCatching { api.handleOAuthCallback(uri, pendingPkce) }
                .onSuccess { s ->
                    if (s != null && s.isSignedIn) {
                        val existingRefresh = session.value.refreshToken
                        store.saveSession(
                            s.copy(
                                refreshToken = s.refreshToken.ifBlank { existingRefresh },
                            ),
                        )
                        refreshAccountData()
                        haptic(H.SUCCESS)
                        if (wasSignedIn) {
                            bindAccountNotice = "Account linked successfully."
                            showToast("Account bound successfully")
                        } else {
                            consumePostAuthDestination()
                            showToast("Signed in as ${s.email}")
                        }
                    } else if (wasSignedIn) {
                        // Some Supabase linking callbacks redirect without new tokens in fragment
                        refreshLinkedIdentities()
                        bindAccountNotice = "Account sync complete."
                        showToast("Account synced")
                    } else {
                        authError = "Could not complete OAuth sign-in."
                    }
                }
                .onFailure { err ->
                    val msg = err.message ?: "OAuth callback failed."
                    haptic(H.ERROR)
                    if (wasSignedIn) {
                        bindAccountError = msg
                        showToast(msg)
                    } else {
                        authError = msg
                    }
                }
            authBusy = false
            bindAccountBusy = false
        }
    }

    fun openBindAccountSheet() {
        bindAccountError = null
        bindAccountNotice = null
        showBindAccountSheet = true
        refreshLinkedIdentities()
    }

    fun refreshLinkedIdentities() {
        if (!session.value.isSignedIn) return
        viewModelScope.launch {
            bindAccountBusy = true
            runCatching {
                val token = validAccessToken()
                api.fetchCurrentUser(token)
            }.onSuccess { user ->
                store.saveSession(
                    session.value.copy(
                        email = user.email.ifBlank { session.value.email },
                        displayName = user.displayName.ifBlank { session.value.displayName },
                        role = user.role,
                        isAdmin = user.isAdmin,
                        identities = user.identities,
                    ),
                )
            }
            bindAccountBusy = false
        }
    }

    fun linkOAuthProvider(provider: String, onOpenUrl: (String) -> Unit) {
        viewModelScope.launch {
            bindAccountBusy = true
            bindAccountError = null
            bindAccountNotice = null
            runCatching {
                val token = validAccessToken()
                api.startLinkOAuthIdentity(token, provider)
            }.onSuccess { started ->
                store.savePendingOAuth(started.pendingPkce)
                bindAccountBusy = false
                onOpenUrl(started.authorizeUrl)
            }.onFailure { err ->
                bindAccountBusy = false
                haptic(H.ERROR)
                bindAccountError = err.message ?: "Could not start $provider account binding."
            }
        }
    }

    fun unlinkIdentity(identity: LinkedIdentity) {
        val currentIdentities = session.value.identities
        if (currentIdentities.size <= 1) {
            bindAccountError = "Keep at least one sign-in method linked to your account."
            return
        }
        if (identity.identityId.isBlank()) {
            bindAccountError = "Missing identity ID. Refresh and try again."
            return
        }
        viewModelScope.launch {
            bindAccountBusy = true
            bindAccountError = null
            bindAccountNotice = null
            runCatching {
                val token = validAccessToken()
                api.unlinkIdentity(token, identity.identityId)
                api.fetchCurrentUser(token)
            }.onSuccess { user ->
                store.saveSession(
                    session.value.copy(
                        email = user.email.ifBlank { session.value.email },
                        displayName = user.displayName.ifBlank { session.value.displayName },
                        role = user.role,
                        isAdmin = user.isAdmin,
                        identities = user.identities,
                    ),
                )
                haptic(H.SUCCESS)
                val label = identity.provider.replaceFirstChar { it.uppercase() }
                bindAccountNotice = "$label account unlinked."
                showToast("Unlinked $label")
            }.onFailure { err ->
                haptic(H.ERROR)
                bindAccountError = err.message ?: "Could not unlink account."
            }
            bindAccountBusy = false
        }
    }

    fun bindEmailPassword(email: String, password: String) {
        val cleanEmail = email.trim()
        val currentEmail = session.value.email.trim()
        val emailChanged = cleanEmail.isNotBlank() && !cleanEmail.equals(currentEmail, ignoreCase = true)
        if (cleanEmail.isBlank() && password.isBlank()) {
            bindAccountError = "Enter an email or password to bind."
            return
        }
        if (password.isNotBlank() && password.length < 6) {
            bindAccountError = "Password must be at least 6 characters."
            return
        }
        viewModelScope.launch {
            bindAccountBusy = true
            bindAccountError = null
            bindAccountNotice = null
            runCatching {
                val token = validAccessToken()
                api.updateUserCredentials(
                    accessToken = token,
                    email = if (emailChanged || currentEmail.isBlank()) cleanEmail.takeIf { it.isNotBlank() } else null,
                    password = password.takeIf { it.isNotBlank() },
                )
                api.fetchCurrentUser(token)
            }.onSuccess { user ->
                store.saveSession(
                    session.value.copy(
                        email = user.email.ifBlank { session.value.email },
                        displayName = user.displayName.ifBlank { session.value.displayName },
                        role = user.role,
                        isAdmin = user.isAdmin,
                        identities = user.identities,
                    ),
                )
                haptic(H.SUCCESS)
                bindAccountNotice = if (emailChanged) {
                    "Credentials saved! Check $cleanEmail to confirm your new email address."
                } else {
                    "Email & password bound to your account."
                }
                showToast("Email & password updated")
            }.onFailure { err ->
                haptic(H.ERROR)
                bindAccountError = err.message ?: "Could not bind email & password."
            }
            bindAccountBusy = false
        }
    }

    fun setReasoningEffort(effort: String) {
        val normalized = normalizeReasoningEffort(effort)
        store.updateSettings { it.copy(reasoningEffort = normalized) }
        haptic(H.SELECTION)
        showToast("Effort: ${reasoningEffortOption(normalized).label}")
    }

    fun signOut() {
        stopAgent()
        store.clearSession()
        store.saveAdminPassphrase("")
        hasAdminAccess = false
        adminBackendMissing = false
        showBindAccountSheet = false
        bindAccountError = null
        bindAccountNotice = null
        overlay = OverlayScreen.NONE
        credits = CreditStatus()
        paymentsOverview = PaymentsOverview()
        activePaymentIntent = null
        userProviders = emptyList()
        announcements = emptyList()
        userNotifications = emptyList()
        activeTodos = emptyList()
        adminDashboard = null
        adminUsers = emptyList()
        adminAppSettings = null
        adminAnnouncements = emptyList()
        adminNotifications = emptyList()
        adminAuditLogs = emptyList()
        selectedUserLedger = emptyList()
        showToast("Signed out")
    }

    private suspend fun validAccessToken(): String {
        val current = session.value
        if (!current.isSignedIn) throw ApiException(401, "unauthorized", "Please sign in first.")
        val nowSec = System.currentTimeMillis() / 1000L
        if (current.expiresAtEpochSec > 0L && nowSec > current.expiresAtEpochSec - 90L && current.refreshToken.isNotBlank()) {
            val refreshed = runCatching { api.refreshSession(current.refreshToken) }.getOrNull()
            if (refreshed != null && refreshed.isSignedIn) {
                store.saveSession(refreshed)
                return refreshed.accessToken
            }
        }
        return current.accessToken
    }

    fun refreshAccountData() {
        if (!session.value.isSignedIn) return
        viewModelScope.launch {
            isRefreshingAccount = true
            runCatching {
                val token = validAccessToken()
                launch {
                    runCatching { api.fetchCredits(token) }.onSuccess { credits = it }
                }
                launch {
                    runCatching { api.fetchModels(token) }.onSuccess { list ->
                        if (list.isNotEmpty()) models = list
                    }
                }
                launch {
                    runCatching { api.fetchPayments(token) }.onSuccess { paymentsOverview = it }
                }
                launch {
                    runCatching { api.fetchProviders(token) }.onSuccess { userProviders = it }
                }
                launch {
                    runCatching { api.fetchAnnouncements(token) }.onSuccess { announcements = it }
                }
                launch {
                    runCatching { syncUserNotifications(token) }
                }
                launch {
                    val user = runCatching { api.fetchCurrentUser(token) }.getOrNull()
                    if (user != null) {
                        store.saveSession(
                            session.value.copy(
                                email = user.email.ifBlank { session.value.email },
                                displayName = user.displayName.ifBlank { session.value.displayName },
                                role = user.role,
                                isAdmin = user.isAdmin,
                                identities = user.identities,
                            ),
                        )
                    }
                    val remoteAdmin = runCatching { api.adminCheckAccess(token, adminPassphrase.value) }.getOrDefault(false)
                    hasAdminAccess = (user?.isAdmin == true) || session.value.isAdmin || remoteAdmin
                }
            }
            delay(250)
            isRefreshingAccount = false
        }
    }

    private suspend fun syncUserNotifications(token: String) {
        val uid = session.value.userId
        if (uid.isBlank()) return
        val fetched = api.fetchUserNotifications(token, uid)
        userNotifications = fetched
        val seen = settings.value.seenNotificationIds
        val newlyArrived = fetched.filter { !it.isRead && it.id !in seen }
        if (newlyArrived.isNotEmpty()) {
            // Post Android OS notification for up to 3 most recent unseen alerts
            newlyArrived.take(3).forEach { item ->
                OpenmiNotifications.show(app, item)
            }
            val updatedSeen = (seen + newlyArrived.map { it.id }).toList().takeLast(200).toSet()
            store.updateSettings { it.copy(seenNotificationIds = updatedSeen) }
        }
    }

    fun markNotificationRead(id: String) {
        userNotifications = userNotifications.map { if (it.id == id) it.copy(isRead = true) else it }
        viewModelScope.launch {
            runCatching {
                val uid = session.value.userId
                if (uid.isNotBlank()) api.markNotificationRead(validAccessToken(), uid, id)
            }
        }
    }

    fun markAllNotificationsRead() {
        val unreadIds = userNotifications.filter { !it.isRead }.map { it.id }
        if (unreadIds.isEmpty()) return
        userNotifications = userNotifications.map { it.copy(isRead = true) }
        viewModelScope.launch {
            runCatching {
                val token = validAccessToken()
                val uid = session.value.userId
                if (uid.isNotBlank()) {
                    unreadIds.forEach { id -> api.markNotificationRead(token, uid, id) }
                }
            }
        }
    }

    // ==================== Settings & Palettes ====================

    fun updateSettings(transform: (AppSettings) -> AppSettings) {
        store.updateSettings(transform)
        _terminalService.value?.setWakeLock(settings.value.terminalKeepAwake)
    }

    fun saveCustomPalette(cp: CustomPalette) {
        updateSettings { s ->
            val updated = s.customPalettes.filterNot { it.id == cp.id } + cp
            s.copy(customPalettes = updated, palette = cp.id, materialYouEnabled = false)
        }
        showToast("Applied palette '${cp.name}'")
    }

    fun dismissAnnouncement(id: String) {
        updateSettings { it.copy(dismissedAnnouncementIds = it.dismissedAnnouncementIds + id) }
    }

    // ==================== Plans, Multi-Currency, Receipt & SociaBuzz ====================

    fun activeCountry(): CountryCurrency {
        val manual = settings.value.selectedCountryCode.trim()
        val code = if (manual.isNotBlank()) manual else CurrencyManager.guessCountryFromDevice()
        return CurrencyManager.getCountry(code)
    }

    fun isCountryManual(): Boolean = settings.value.selectedCountryCode.isNotBlank()

    fun setCountryManual(iso2: String) {
        val clean = iso2.trim().uppercase()
        updateSettings { it.copy(selectedCountryCode = clean) }
    }

    fun resetCountryToAuto() {
        updateSettings { it.copy(selectedCountryCode = "") }
    }

    fun refreshFxRates(force: Boolean = false) {
        val now = System.currentTimeMillis()
        if (!force && fxRatesLive && now - fxLastFetchMs < CurrencyManager.FX_TTL_MS) return
        viewModelScope.launch {
            val live = api.fetchLiveFxRatesMyr()
            if (live != null && live.isNotEmpty()) {
                fxRates = CurrencyManager.FALLBACK_RATES_MYR + live + ("MYR" to 1.0)
                fxRatesLive = true
                fxLastFetchMs = System.currentTimeMillis()
            }
        }
    }

    fun openPayDeepLink(planId: String?) {
        val cleanPlan = planId?.trim()?.takeIf { it in setOf("pass-15", "pass-30", "ultra-30", "wallet-topup") }
        if (!session.value.isSignedIn) {
            pendingPostAuthOverlay = OverlayScreen.PLANS
            pendingPostAuthPlanId = cleanPlan
            authNotice = if (cleanPlan != null) {
                "Sign in to continue to checkout for $cleanPlan."
            } else {
                "Sign in to view plans and checkout."
            }
            return
        }
        selectedPlanDeepLink = cleanPlan
        overlay = OverlayScreen.PLANS
        refreshAccountData()
    }

    fun openReceiptDeepLink(planId: String? = null) {
        val cleanPlan = planId?.trim()?.takeIf { it in setOf("pass-15", "pass-30", "ultra-30", "wallet-topup") }
        if (!session.value.isSignedIn) {
            pendingPostAuthOverlay = OverlayScreen.RECEIPT
            pendingPostAuthPlanId = cleanPlan
            authNotice = "Sign in to upload your proof of payment."
            return
        }
        selectedPlanDeepLink = cleanPlan
        overlay = OverlayScreen.RECEIPT
        refreshAccountData()
        refreshCaptchaConfig()
    }

    private fun consumePostAuthDestination() {
        val dest = pendingPostAuthOverlay ?: return
        val plan = pendingPostAuthPlanId
        pendingPostAuthOverlay = null
        pendingPostAuthPlanId = null
        selectedPlanDeepLink = plan
        overlay = dest
        if (dest == OverlayScreen.RECEIPT) {
            refreshCaptchaConfig()
        }
    }

    fun refreshCaptchaConfig() {
        viewModelScope.launch {
            receiptCaptchaEnabled = api.fetchCaptchaEnabled()
        }
    }

    fun uploadReceipt(
        planId: String,
        localAmount: Double,
        reference: String,
        rawNote: String,
        file: ReceiptFileDraft,
        turnstileToken: String = "",
        onSuccess: () -> Unit = {},
    ) {
        if (receiptUploadBusy) return
        if (!localAmount.isFinite() || localAmount <= 0.0) {
            showToast("Please enter a valid payment amount greater than 0.")
            return
        }
        if (reference.isBlank()) {
            showToast("Please enter your SociaBuzz transaction reference.")
            return
        }
        if (file.sizeBytes > 5L * 1024L * 1024L) {
            showToast("Receipt file must be 5 MB or smaller.")
            return
        }

        val country = activeCountry()
        val convUnit = CurrencyManager.convertFromMyr(1.0, country.currency, fxRates)
        val activeCurr = convUnit.currency
        val amountMyr = kotlin.math.round(CurrencyManager.convertToMyr(localAmount, activeCurr, fxRates) * 100.0) / 100.0
        val cleanNote = rawNote.trim()
        val noteWithCurrency = if (activeCurr == "MYR") {
            cleanNote
        } else {
            val tag = "[Paid ${CurrencyManager.formatMoney(localAmount, activeCurr)}]"
            if (cleanNote.isBlank()) tag else "$tag $cleanNote"
        }.take(500)

        viewModelScope.launch {
            receiptUploadBusy = true
            runCatching {
                val token = validAccessToken()
                api.uploadPaymentReceipt(
                    accessToken = token,
                    planId = planId,
                    amountMyr = amountMyr,
                    reference = reference.trim(),
                    note = noteWithCurrency,
                    fileName = file.displayName,
                    mimeType = file.mimeType,
                    fileBytes = file.bytes,
                    turnstileToken = turnstileToken,
                )
            }.onSuccess {
                haptic(H.SUCCESS)
                showToast("Receipt submitted! Your pass will activate once approved.")
                refreshAccountData()
                onSuccess()
            }.onFailure { err ->
                haptic(H.ERROR)
                showToast(err.message ?: "Receipt upload failed")
            }
            receiptUploadBusy = false
        }
    }

    fun createSociaBuzzIntent(planId: String, onReady: (PaymentIntentInfo, String) -> Unit) {
        viewModelScope.launch {
            runCatching {
                val token = validAccessToken()
                val intent = api.createPaymentIntent(token, planId)
                activePaymentIntent = intent
                val payLink = paymentsOverview.paymentLink.ifBlank { credits.paymentLink }
                onReady(intent, payLink)
            }.onFailure { err ->
                showToast(err.message ?: "Could not create payment code")
            }
        }
    }

    fun convertCoinsToPass(planId: String) {
        viewModelScope.launch {
            runCatching {
                val token = validAccessToken()
                api.convertCoinsToPass(token, planId)
            }.onSuccess {
                showToast("Pass activated from Coins!")
                refreshAccountData()
            }.onFailure { err ->
                showToast(err.message ?: "Coin conversion failed")
            }
        }
    }

    fun addUserByokProvider(name: String, preset: String, baseUrl: String, key: String, modelCsv: String) {
        viewModelScope.launch {
            runCatching {
                val token = validAccessToken()
                val modelList = modelCsv.split(',', '\n').map { it.trim() }.filter { it.isNotEmpty() }
                api.createProvider(token, name, preset, baseUrl, key, modelList)
            }.onSuccess {
                showToast("Provider '${it.name}' saved")
                refreshAccountData()
            }.onFailure { err ->
                showToast(err.message ?: "Failed to save provider")
            }
        }
    }

    fun removeUserByokProvider(id: String) {
        viewModelScope.launch {
            runCatching {
                val token = validAccessToken()
                api.deleteProvider(token, id)
            }.onSuccess {
                showToast("Provider removed")
                refreshAccountData()
            }.onFailure { err ->
                showToast(err.message ?: "Failed to remove provider")
            }
        }
    }

    // ==================== Workspace & Conversations ====================

    fun activeWorkspaceDir(): File {
        val configured = settings.value.activeWorkspacePath.trim()
        val f = if (configured.isNotBlank()) File(configured) else paths.projectsDir
        if (!f.exists()) f.mkdirs()
        return f
    }

    fun activeProjectName(s: AppSettings = settings.value): String {
        val dir = if (s.activeWorkspacePath.isNotBlank()) File(s.activeWorkspacePath) else paths.projectsDir
        val canon = runCatching { dir.canonicalPath }.getOrDefault(dir.absolutePath)
        val matched = s.savedProjects.firstOrNull { it.path == canon }
        if (matched != null && matched.name.isNotBlank()) return matched.name
        val projectsCanon = runCatching { paths.projectsDir.canonicalPath }.getOrDefault(paths.projectsDir.absolutePath)
        if (canon == projectsCanon) return "App Projects"
        return dir.name.ifBlank { "Projects" }
    }

    fun setWorkspaceDir(dir: File) {
        dir.mkdirs()
        val canonical = runCatching { dir.canonicalPath }.getOrDefault(dir.absolutePath)
        updateSettings { it.copy(activeWorkspacePath = canonical) }
        workspaceRefreshTick++
        val label = settings.value.savedProjects.firstOrNull { it.path == canonical }?.name
            ?: dir.name.ifBlank { "Projects" }
        showToast("Selected project: $label")
    }

    fun createProject(name: String, dir: File): SavedProject {
        dir.mkdirs()
        val cleanName = name.trim().ifBlank { dir.name.ifBlank { "Project" } }
        val canonical = runCatching { dir.canonicalPath }.getOrDefault(dir.absolutePath)
        val project = SavedProject(
            id = "proj_${System.currentTimeMillis()}",
            name = cleanName,
            path = canonical,
        )
        updateSettings { s ->
            val withoutDup = s.savedProjects.filterNot { it.path == canonical }
            s.copy(
                activeWorkspacePath = canonical,
                savedProjects = listOf(project) + withoutDup,
            )
        }
        workspaceRefreshTick++
        showToast("Project \"$cleanName\" selected")
        return project
    }

    fun renameSavedProjectPath(oldDir: File, newDir: File) {
        val oldCanon = runCatching { oldDir.canonicalPath }.getOrDefault(oldDir.absolutePath)
        val newCanon = runCatching { newDir.canonicalPath }.getOrDefault(newDir.absolutePath)
        updateSettings { s ->
            val updatedProjects = s.savedProjects.map { proj ->
                when {
                    proj.path == oldCanon -> proj.copy(
                        name = if (proj.name == oldDir.name) newDir.name else proj.name,
                        path = newCanon,
                    )
                    proj.path.startsWith("$oldCanon/") -> proj.copy(
                        path = newCanon + proj.path.removePrefix(oldCanon),
                    )
                    else -> proj
                }
            }
            val updatedActive = when {
                s.activeWorkspacePath == oldCanon -> newCanon
                s.activeWorkspacePath.startsWith("$oldCanon/") -> newCanon + s.activeWorkspacePath.removePrefix(oldCanon)
                else -> s.activeWorkspacePath
            }
            s.copy(savedProjects = updatedProjects, activeWorkspacePath = updatedActive)
        }
    }

    fun removeSavedProjectByPath(dir: File) {
        val canon = runCatching { dir.canonicalPath }.getOrDefault(dir.absolutePath)
        updateSettings { s ->
            s.copy(
                savedProjects = s.savedProjects.filterNot {
                    it.path == canon || it.path.startsWith("$canon/")
                },
            )
        }
    }

    fun removeSavedProject(id: String) {
        updateSettings { s ->
            s.copy(savedProjects = s.savedProjects.filterNot { it.id == id })
        }
        showToast("Removed from project list")
    }

    fun activeConversation(): ChatConversation {
        val list = conversations.value
        return list.firstOrNull { it.id == activeConversationId }
            ?: list.firstOrNull()
            ?: createNewConversation()
    }

    private fun ensureActiveConversation() {
        val top = conversations.value.firstOrNull()
        if (top != null && top.messages.isEmpty()) {
            activeConversationId = top.id
        } else {
            createNewConversation()
        }
    }

    fun startFreshChatOnReopen() {
        if (isAgentRunning) return
        val active = conversations.value.firstOrNull { it.id == activeConversationId }
        if (active != null && active.messages.isEmpty()) return
        ensureActiveConversation()
    }

    fun activeModelInfo(): ModelInfo? {
        val id = settings.value.selectedModel.ifBlank { "openmi-default" }
        return models.firstOrNull { it.id == id }
    }

    fun isActiveModelVisionCapable(): Boolean {
        val m = activeModelInfo()
        return m?.isVisionCapable ?: isVisionModel(settings.value.selectedModel)
    }

    fun stageChatAttachmentsFromUris(uris: List<Uri>, forceImages: Boolean = false) {
        if (uris.isEmpty()) return
        val remaining = (ChatAttachmentStore.MAX_ATTACHMENTS_PER_MESSAGE - pendingChatAttachments.size).coerceAtLeast(0)
        if (remaining <= 0) {
            haptic(H.WARNING)
            showToast("You can attach up to ${ChatAttachmentStore.MAX_ATTACHMENTS_PER_MESSAGE} items per message.")
            return
        }
        val toProcess = uris.take(remaining)
        viewModelScope.launch {
            isPreparingAttachment = true
            val added = mutableListOf<ChatAttachment>()
            var lastError: String? = null
            for (uri in toProcess) {
                ChatAttachmentStore.prepareFromUri(app, uri, forceImage = forceImages)
                    .onSuccess { added += it }
                    .onFailure { err -> lastError = err.message }
            }
            if (added.isNotEmpty()) {
                pendingChatAttachments = (pendingChatAttachments + added).take(ChatAttachmentStore.MAX_ATTACHMENTS_PER_MESSAGE)
                haptic(H.SUCCESS)
                val hasImages = added.any { it.isImage }
                if (hasImages && !isActiveModelVisionCapable()) {
                    showToast("Switch to a vision-capable model to send pictures.")
                }
            } else if (!lastError.isNullOrBlank()) {
                haptic(H.ERROR)
                showToast(lastError)
            }
            if (uris.size > remaining) {
                showToast("Attached $remaining item(s) (max ${ChatAttachmentStore.MAX_ATTACHMENTS_PER_MESSAGE} per message).")
            }
            isPreparingAttachment = false
        }
    }

    fun stageChatCameraPhoto(file: File) {
        if (pendingChatAttachments.size >= ChatAttachmentStore.MAX_ATTACHMENTS_PER_MESSAGE) {
            runCatching { file.delete() }
            haptic(H.WARNING)
            showToast("You can attach up to ${ChatAttachmentStore.MAX_ATTACHMENTS_PER_MESSAGE} items per message.")
            return
        }
        viewModelScope.launch {
            isPreparingAttachment = true
            ChatAttachmentStore.prepareFromCameraFile(app, file)
                .onSuccess { att ->
                    pendingChatAttachments = pendingChatAttachments + att
                    haptic(H.SUCCESS)
                    if (!isActiveModelVisionCapable()) {
                        showToast("Switch to a vision-capable model to send pictures.")
                    }
                }
                .onFailure { err ->
                    haptic(H.ERROR)
                    showToast(err.message ?: "Could not attach photo")
                }
            isPreparingAttachment = false
        }
    }

    fun removePendingChatAttachment(id: String) {
        val removed = pendingChatAttachments.firstOrNull { it.id == id }
        pendingChatAttachments = pendingChatAttachments.filterNot { it.id == id }
        if (removed != null && removed.localPath.isNotBlank()) {
            runCatching { File(removed.localPath).delete() }
        }
        haptic(H.SELECTION)
    }

    fun clearPendingChatAttachments() {
        val toDelete = pendingChatAttachments
        pendingChatAttachments = emptyList()
        toDelete.forEach { att ->
            if (att.localPath.isNotBlank()) runCatching { File(att.localPath).delete() }
        }
    }

    fun createNewConversation(): ChatConversation {
        stopAgent()
        clearPendingChatAttachments()
        val conv = ChatConversation(
            id = UUID.randomUUID().toString(),
            title = "New Chat",
            modelId = settings.value.selectedModel,
            workspacePath = activeWorkspaceDir().absolutePath,
        )
        store.saveConversations(listOf(conv) + conversations.value)
        activeConversationId = conv.id
        activeTodos = emptyList()
        return conv
    }

    fun selectConversation(id: String) {
        stopAgent()
        activeConversationId = id
        showHistorySheet = false
    }

    fun deleteConversation(id: String) {
        val remaining = conversations.value.filterNot { it.id == id }
        store.saveConversations(remaining)
        if (activeConversationId == id) {
            if (remaining.isNotEmpty()) activeConversationId = remaining.first().id
            else createNewConversation()
        }
    }

    private fun updateConversation(
        convId: String,
        persist: Boolean = true,
        transform: (ChatConversation) -> ChatConversation,
    ) {
        store.updateConversations(persist = persist) { list ->
            list.map { if (it.id == convId) transform(it).copy(updatedAtMs = System.currentTimeMillis()) else it }
        }
    }

    // ==================== Autonomous AI Chat & Always Auto-Run Loop ====================

    fun stopAgent() {
        agentJob?.cancel()
        agentJob = null
        shellEngine.cancelActiveCommand()
        isAgentRunning = false
        val conv = conversations.value.firstOrNull { it.id == activeConversationId } ?: return
        updateConversation(conv.id, persist = true) { c ->
            c.copy(
                messages = c.messages.map { m ->
                    val hasRunningTools = m.tools.any { it.isRunning }
                    if (m.isStreaming || hasRunningTools) {
                        m.copy(
                            isStreaming = false,
                            tools = m.tools.map { t -> if (t.isRunning) t.copy(isRunning = false, exitCode = -1) else t },
                        )
                    } else m
                },
            )
        }
    }

    fun sendMessage(prompt: String) {
        val clean = prompt.trim()
        val staged = pendingChatAttachments
        if ((clean.isBlank() && staged.isEmpty()) || isAgentRunning) return

        if (staged.any { it.isImage } && !isActiveModelVisionCapable()) {
            haptic(H.WARNING)
            val label = activeModelInfo()?.shownName ?: settings.value.selectedModel
            showToast("$label doesn't support images. Switch to a vision model or remove the picture.")
            showModelSheet = true
            return
        }

        val conv = activeConversation()
        val convId = conv.id
        val userMsg = ChatMessage(
            id = UUID.randomUUID().toString(),
            role = "user",
            content = clean,
            attachments = staged,
        )
        pendingChatAttachments = emptyList()

        val newTitle = if (conv.messages.isEmpty()) {
            clean.ifBlank {
                val first = staged.first()
                if (first.isImage) "Image: ${first.displayName}" else "File: ${first.displayName}"
            }.take(42)
        } else {
            conv.title
        }

        updateConversation(convId, persist = true) { c ->
            c.copy(title = newTitle, messages = c.messages + userMsg)
        }

        isAgentRunning = true
        agentJob = viewModelScope.launch {
            var wasCancelled = false
            try {
                runAgentLoop(convId)
            } catch (e: kotlinx.coroutines.CancellationException) {
                wasCancelled = true
                throw e
            } catch (e: Exception) {
                val errMsg = ChatMessage(
                    id = UUID.randomUUID().toString(),
                    role = "assistant",
                    error = e.message ?: "Request failed",
                )
                updateConversation(convId, persist = true) { c -> c.copy(messages = c.messages + errMsg) }
            } finally {
                isAgentRunning = false
                if (wasCancelled) {
                    // Give the server's abort handler a moment to commit partial turn usage before fetching credits.
                    viewModelScope.launch {
                        delay(700)
                        refreshCreditsOnly()
                    }
                } else {
                    refreshAccountData()
                }
            }
        }
    }

    private fun applyTurnUsage(done: ChatStreamEvent.Done) {
        val hasServerBalance = done.passQuotaRemaining != null || done.quotaWallet != null || done.debtUnits != null
        if (hasServerBalance) {
            credits = credits.copy(
                passQuotaRemaining = done.passQuotaRemaining ?: credits.passQuotaRemaining,
                quotaWallet = done.quotaWallet ?: credits.quotaWallet,
                debtUnits = done.debtUnits ?: credits.debtUnits,
            )
        } else {
            refreshCreditsOnly()
        }
    }

    private fun refreshCreditsOnly() {
        if (!session.value.isSignedIn) return
        viewModelScope.launch {
            runCatching {
                val token = validAccessToken()
                api.fetchCredits(token)
            }.onSuccess { credits = it }
        }
    }

    private suspend fun runAgentLoop(convId: String) {
        val workspaceDir = activeWorkspaceDir()
        val modelId = settings.value.selectedModel.ifBlank { "openmi-default" }
        val reasoningEffort = normalizeReasoningEffort(settings.value.reasoningEffort)
        val supportsVision = isActiveModelVisionCapable()
        val maxImagesInHistory = if (credits.isPaid || credits.isUltra || activeModelInfo()?.isByok == true) 10 else 5

        // Build wire message history sent to /functions/v1/chat
        val wireMessages = mutableListOf<JsonObject>()
        wireMessages += buildJsonObject {
            put("role", "system")
            put("content", toolExecutor.buildRuntimeSystemContext(workspaceDir) + "\n\n" + SubAgents.MAIN_AGENT_HINT)
        }
        val currentConv = conversations.value.firstOrNull { it.id == convId } ?: return
        val recentMsgs = currentConv.messages.takeLast(30)

        // Prioritize keeping full base64 images on the newest user messages within the plan image cap
        val imageEnabledMsgIds = mutableSetOf<String>()
        if (supportsVision) {
            var remainingImages = maxImagesInHistory
            for (msg in recentMsgs.asReversed()) {
                if (msg.role != "user") continue
                val imgCount = msg.attachments.count { it.isImage }
                if (imgCount > 0 && imgCount <= remainingImages) {
                    imageEnabledMsgIds += msg.id
                    remainingImages -= imgCount
                }
            }
        }

        for (msg in recentMsgs) {
            if (msg.role == "user") {
                val wireMsg = ChatAttachmentStore.buildWireUserMessage(
                    msg = msg,
                    includeImages = supportsVision && msg.id in imageEnabledMsgIds,
                )
                if (wireMsg != null) wireMessages += wireMsg
            } else if (msg.role == "assistant") {
                val combined = buildString {
                    if (msg.content.isNotBlank()) append(msg.content)
                    if (msg.tools.isNotEmpty()) {
                        msg.tools.forEach { t ->
                            append("\n[Tool ${t.toolName}: ${t.inputPreview}]\n${t.output.take(1500)}")
                        }
                    }
                }.trim()
                if (combined.isNotBlank()) {
                    wireMessages += buildJsonObject {
                        put("role", msg.role)
                        put("content", combined)
                    }
                }
            }
        }

        val assistantMsgId = UUID.randomUUID().toString()
        updateConversation(convId, persist = true) { c ->
            c.copy(
                messages = c.messages + ChatMessage(
                    id = assistantMsgId,
                    role = "assistant",
                    isStreaming = true,
                ),
            )
        }

        val runner = OpenmiAgentRunner(
            stream = { msgs, allowed, onEvent ->
                api.streamChat(validAccessToken(), modelId, msgs, reasoningEffort, allowed, onEvent)
            },
            executeTool = { tc, onLive ->
                if (tc.toolName == "spawn_agent") {
                    runExploreSubAgent(tc.arguments, workspaceDir, modelId, reasoningEffort) { line ->
                        updateAssistantMessage(convId, assistantMsgId, persist = false) { m ->
                            m.copy(
                                tools = m.tools.map { t ->
                                    if (t.callId == tc.callId) t.copy(progressLog = (t.progressLog + line + "\n").takeLast(6000)) else t
                                },
                            )
                        }
                    }
                } else {
                    toolExecutor.execute(
                        toolName = tc.toolName,
                        args = tc.arguments,
                        workspaceDir = workspaceDir,
                        onLiveOutput = onLive,
                        confirmCommand = { cmd, reason -> requestCommandApproval(cmd, reason, workspaceDir) },
                    )
                }
            },
            summarize = { n, a -> toolExecutor.summarizeCall(n, a) },
            parallelTools = setOf("spawn_agent"),
        )
        val liveBufs = mutableMapOf<String, StringBuilder>()
        val hooks = object : AgentHooks {
            override fun onThinking(text: String) {
                updateAssistantMessage(convId, assistantMsgId, persist = false) { m -> m.copy(thinking = m.thinking + text) }
            }

            override fun onText(text: String) {
                updateAssistantMessage(convId, assistantMsgId, persist = false) { m -> m.copy(content = m.content + text) }
            }

            override fun onToolStart(call: ChatStreamEvent.ToolCall, summary: String, preview: String) {
                val cmdTimeoutSec = if (call.toolName == "run_command") {
                    val reqMs = call.arguments["timeout_ms"]?.jsonPrimitive?.longOrNull
                    (OpenmiShellEngine.resolveCommandTimeoutMs(reqMs) / 1000L).toInt()
                } else 0
                val item = ToolExecutionItem(
                    callId = call.callId,
                    toolName = call.toolName,
                    summary = summary,
                    inputPreview = preview,
                    isRunning = true,
                    timeoutSec = cmdTimeoutSec,
                )
                updateAssistantMessage(convId, assistantMsgId, persist = true) { m -> m.copy(tools = m.tools + item) }
            }

            override fun onToolLive(callId: String, chunk: String) {
                val buf = liveBufs.getOrPut(callId) { StringBuilder() }
                buf.append(chunk)
                val snapshot = buf.toString().takeLast(6000)
                updateAssistantMessage(convId, assistantMsgId, persist = false) { m ->
                    m.copy(tools = m.tools.map { t -> if (t.callId == callId) t.copy(output = snapshot) else t })
                }
            }

            override fun onToolDone(call: ChatStreamEvent.ToolCall, output: ToolExecutionOutput, durationMs: Long) {
                output.updatedTodos?.let { activeTodos = it }
                updateAssistantMessage(convId, assistantMsgId, persist = true) { m ->
                    m.copy(
                        tools = m.tools.map { t ->
                            if (t.callId == call.callId) {
                                t.copy(
                                    output = output.resultText,
                                    exitCode = output.exitCode,
                                    isRunning = false,
                                    durationMs = durationMs,
                                    timedOut = output.timedOut,
                                    subRequests = output.subAgentRequests,
                                )
                            } else t
                        },
                    )
                }
            }

            override fun onTurnEnd() {
                // Add spacing if assistant starts writing again on the next turn
                updateAssistantMessage(convId, assistantMsgId, persist = false) { m ->
                    if (m.content.isNotBlank() && !m.content.endsWith("\n\n")) m.copy(content = m.content + "\n\n") else m
                }
            }

            override fun onTurnUsage(done: ChatStreamEvent.Done) {
                applyTurnUsage(done)
            }
        }

        try {
            val result = runner.run(wireMessages, RunConfig(), hooks)
            result.error?.let { err ->
                updateAssistantMessage(convId, assistantMsgId, persist = true) { m ->
                    m.copy(
                        error = err,
                        isStreaming = false,
                        tools = m.tools.map { t -> if (t.isRunning) t.copy(isRunning = false, exitCode = -1) else t },
                    )
                }
            }
        } catch (e: kotlinx.coroutines.CancellationException) {
            throw e
        } catch (e: Exception) {
            updateAssistantMessage(convId, assistantMsgId, persist = true) { m ->
                m.copy(
                    error = e.message ?: "Request failed",
                    isStreaming = false,
                    tools = m.tools.map { t -> if (t.isRunning) t.copy(isRunning = false, exitCode = -1) else t },
                )
            }
        } finally {
            updateAssistantMessage(convId, assistantMsgId, persist = true) { m ->
                m.copy(
                    isStreaming = false,
                    tools = m.tools.map { t -> if (t.isRunning) t.copy(isRunning = false, exitCode = -1) else t },
                )
            }
        }
    }

    private suspend fun runExploreSubAgent(
        args: JsonObject,
        workspaceDir: java.io.File,
        modelId: String,
        reasoningEffort: String,
        onProgress: (String) -> Unit,
    ): ToolExecutionOutput {
        val req = SubAgents.parseSpawn(args, depth = 0)
        val ok = when (req) {
            is SubAgents.SpawnRequest.Refused -> return ToolExecutionOutput(req.message, exitCode = 1)
            is SubAgents.SpawnRequest.Ok -> req
        }
        val child = OpenmiAgentRunner(
            stream = { msgs, allowed, onEvent ->
                api.streamChat(validAccessToken(), modelId, msgs, reasoningEffort, allowed, onEvent)
            },
            executeTool = { tc, onLive -> toolExecutor.execute(tc.toolName, tc.arguments, workspaceDir, onLive) },
            summarize = { n, a -> toolExecutor.summarizeCall(n, a) },
        )
        val messages = listOf(
            buildJsonObject {
                put("role", "system")
                put("content", SubAgents.EXPLORE_SYSTEM_PROMPT + "\n\n" + toolExecutor.buildRuntimeSystemContext(workspaceDir))
            },
            buildJsonObject {
                put("role", "user")
                put("content", SubAgents.buildChildPrompt(ok.prompt, ok.context))
            },
        )
        val cfg = RunConfig(
            allowedTools = SubAgents.EXPLORE_TOOLS,
            maxIterations = SubAgents.MAX_SUBAGENT_ITERATIONS,
            toolResultCap = SubAgents.MAX_TOOL_RESULT_CHARS,
            maxHistoryChars = SubAgents.MAX_HISTORY_CHARS,
            finalizeOnFailure = true,
        )
        val progressHooks = object : AgentHooks {
            override fun onToolStart(call: ChatStreamEvent.ToolCall, summary: String, preview: String) {
                onProgress("→ $summary ${preview.take(100)}")
            }

            override fun onTurnUsage(done: ChatStreamEvent.Done) {
                applyTurnUsage(done)
            }
        }
        val result = child.run(messages, cfg, progressHooks)
        val summary = SubAgents.formatSummary(result.finalText)
        val text = if (result.error != null) "$summary\n\n(sub-agent stopped early: ${result.error})" else summary
        return ToolExecutionOutput(
            text,
            exitCode = if (result.error != null && result.finalText.isBlank()) 1 else 0,
            subAgentRequests = result.requests,
        )
    }

    private fun updateAssistantMessage(
        convId: String,
        msgId: String,
        persist: Boolean = true,
        transform: (ChatMessage) -> ChatMessage,
    ) {
        updateConversation(convId, persist = persist) { c ->
            c.copy(messages = c.messages.map { if (it.id == msgId) transform(it) else it })
        }
    }

    // ==================== Admin Panel ====================

    fun unlockAdminWithPassphrase(passphrase: String) {
        viewModelScope.launch {
            adminBusy = true
            val cleanPass = passphrase.trim()
            runCatching {
                val token = validAccessToken()
                val ok = api.adminCheckAccess(token, cleanPass)
                if (ok) {
                    store.saveAdminPassphrase(cleanPass)
                    hasAdminAccess = true
                    adminBackendMissing = false
                    overlay = OverlayScreen.ADMIN
                    loadAdminAll()
                    showToast("Admin access unlocked")
                } else {
                    showToast("Admin access denied. Check passphrase or admin role.")
                }
            }.onFailure { err ->
                if (err is ApiException && err.statusCode == 404) {
                    adminBackendMissing = true
                    showToast("Deploy supabase/functions/mobile-admin first")
                } else {
                    showToast(err.message ?: "Admin check failed")
                }
            }
            adminBusy = false
        }
    }

    fun loadAdminAll(userQuery: String = "") {
        viewModelScope.launch {
            adminBusy = true
            adminBackendMissing = false
            runCatching {
                val token = validAccessToken()
                val pass = adminPassphrase.value
                coroutineScope {
                    val dashDef = async { api.adminDashboard(token, pass) }
                    val usersDef = async { api.adminSearchUsers(token, pass, userQuery) }
                    val settingsDef = async { api.adminGetSettings(token, pass) }
                    val announcementsDef = async { runCatching { api.adminListAnnouncements(token, pass) }.getOrNull() }
                    val notificationsDef = async { api.adminListNotifications(token, pass) }
                    val auditDef = async { api.adminListAuditLogs(token, pass) }

                    adminDashboard = dashDef.await()
                    adminUsers = usersDef.await()
                    adminAppSettings = settingsDef.await()
                    announcementsDef.await()?.let { adminAnnouncements = it }
                    adminNotifications = notificationsDef.await()
                    adminAuditLogs = auditDef.await()
                }
            }.onFailure { err ->
                if (err is ApiException && err.statusCode == 404) {
                    adminBackendMissing = true
                } else {
                    showToast(err.message ?: "Failed to load admin panel")
                }
            }
            adminBusy = false
        }
    }

    fun searchAdminUsers(query: String) {
        viewModelScope.launch {
            runCatching {
                val token = validAccessToken()
                adminUsers = api.adminSearchUsers(token, adminPassphrase.value, query)
            }.onFailure { showToast(it.message ?: "Search failed") }
        }
    }

    fun adminToggleBan(user: AdminUserRow) {
        viewModelScope.launch {
            runCatching {
                val token = validAccessToken()
                api.adminSetBan(token, adminPassphrase.value, user.id, !user.isBanned)
            }.onSuccess {
                showToast(if (!user.isBanned) "Banned ${user.email}" else "Unbanned ${user.email}")
                loadAdminAll()
            }.onFailure { showToast(it.message ?: "Ban update failed") }
        }
    }

    fun adminToggleAdminRole(user: AdminUserRow) {
        viewModelScope.launch {
            runCatching {
                val token = validAccessToken()
                api.adminSetUserRole(token, adminPassphrase.value, user.id, !user.isAdmin)
            }.onSuccess {
                showToast(if (!user.isAdmin) "Promoted ${user.email} to Admin" else "Removed Admin from ${user.email}")
                loadAdminAll()
            }.onFailure { showToast(it.message ?: "Role update failed") }
        }
    }

    fun adminGrantTokens(userId: String, unitsDelta: Long, note: String) {
        viewModelScope.launch {
            runCatching {
                val token = validAccessToken()
                api.adminGrantQuota(token, adminPassphrase.value, userId, unitsDelta, note)
            }.onSuccess {
                showToast("Updated tokens (${if (unitsDelta >= 0) "+" else ""}${formatTokens(unitsDelta)})")
                loadAdminAll()
                refreshAccountData()
            }.onFailure { showToast(it.message ?: "Token grant failed") }
        }
    }

    fun adminAdjustUserCoins(userId: String, coinDelta: Long, note: String) {
        viewModelScope.launch {
            runCatching {
                val token = validAccessToken()
                api.adminAdjustCoins(token, adminPassphrase.value, userId, coinDelta, note)
            }.onSuccess {
                showToast("Updated coins (${if (coinDelta >= 0) "+" else ""}$coinDelta)")
                loadAdminAll()
                refreshAccountData()
            }.onFailure { showToast(it.message ?: "Coin adjustment failed") }
        }
    }

    fun adminResetUsage(userId: String, clearDebt: Boolean = true, note: String = "Admin reset usage") {
        viewModelScope.launch {
            runCatching {
                val token = validAccessToken()
                api.adminResetUserUsage(token, adminPassphrase.value, userId, clearDebt, note)
            }.onSuccess {
                showToast("Reset daily usage & cleared debt")
                loadAdminAll()
                refreshAccountData()
            }.onFailure { showToast(it.message ?: "Reset failed") }
        }
    }

    fun loadAdminUserLedger(userId: String) {
        selectedUserLedger = emptyList()
        viewModelScope.launch {
            runCatching {
                val token = validAccessToken()
                selectedUserLedger = api.adminUserLedger(token, adminPassphrase.value, userId)
            }
        }
    }

    fun adminGrantSubscriptionPass(userId: String, tier: String, days: Int, bundleUnits: Long, note: String) {
        viewModelScope.launch {
            runCatching {
                val token = validAccessToken()
                api.adminGrantPass(token, adminPassphrase.value, userId, tier, days, bundleUnits, note)
            }.onSuccess {
                showToast(if (tier == "revoke") "Pass revoked" else "Granted $tier pass ($days days, ${formatTokens(bundleUnits)})")
                loadAdminAll()
                refreshAccountData()
            }.onFailure { showToast(it.message ?: "Pass update failed") }
        }
    }

    fun adminDecidePayment(paymentId: String, approve: Boolean) {
        adminReviewPayment(
            paymentId = paymentId,
            decision = if (approve) "approved" else "rejected",
            decisionNote = if (approve) "Approved in Openmi Android" else "Rejected in Openmi Android",
        )
    }

    fun adminReviewPayment(
        paymentId: String,
        decision: String, // approved | rejected | converted
        decisionNote: String = "",
        creditGranted: Int? = null,
        overridePlanId: String? = null,
    ) {
        if (adminBusy) return
        viewModelScope.launch {
            adminBusy = true
            runCatching {
                val token = validAccessToken()
                api.adminReviewPayment(
                    accessToken = token,
                    passphrase = adminPassphrase.value,
                    paymentId = paymentId,
                    decision = decision,
                    decisionNote = decisionNote,
                    creditGranted = creditGranted,
                    overridePlanId = overridePlanId,
                )
            }.onSuccess {
                val msg = when (decision) {
                    "approved" -> "Payment approved${overridePlanId?.let { " as $it" } ?: ""} & user notified"
                    "converted" -> "Payment converted to credits & user notified"
                    else -> "Payment rejected & user notified"
                }
                showToast(msg)
                loadAdminAll()
            }.onFailure { showToast(it.message ?: "Payment decision failed") }
            adminBusy = false
        }
    }

    fun adminSimulateWebhook(
        supporterEmail: String,
        amount: Double,
        currency: String,
        message: String,
        externalId: String = "",
    ) {
        if (adminSimWebhookBusy) return
        viewModelScope.launch {
            adminSimWebhookBusy = true
            adminSimWebhookResult = null
            runCatching {
                val token = validAccessToken()
                api.adminSimulateWebhook(
                    accessToken = token,
                    passphrase = adminPassphrase.value,
                    supporterEmail = supporterEmail,
                    amount = amount,
                    currency = currency,
                    message = message,
                    externalId = externalId,
                )
            }.onSuccess { resp ->
                adminSimWebhookResult = resp.toString()
                val status = resp["result"]?.let { elem ->
                    (elem as? JsonObject)?.get("status")?.jsonPrimitive?.content
                } ?: "done"
                showToast("Webhook test: $status")
                loadAdminAll()
            }.onFailure { err ->
                adminSimWebhookResult = """{"error":"${err.message ?: "Simulation failed"}"}"""
                showToast(err.message ?: "Simulation failed")
            }
            adminSimWebhookBusy = false
        }
    }

    fun adminPatchAppSettings(fields: JsonObject, toastMessage: String = "Remote setting updated") {
        viewModelScope.launch {
            adminBusy = true
            runCatching {
                val token = validAccessToken()
                adminAppSettings = api.adminPatchSettings(token, adminPassphrase.value, fields)
            }.onSuccess {
                showToast(toastMessage)
                loadAdminAll()
                refreshAccountData()
            }.onFailure { showToast(it.message ?: "Failed to update setting") }
            adminBusy = false
        }
    }

    fun adminSaveAppSettings(
        updated: AdminAppSettings,
        newGlobalApiKey: String?,
        includeStepLimits: Boolean = false,
    ) {
        viewModelScope.launch {
            adminBusy = true
            runCatching {
                val token = validAccessToken()
                adminAppSettings = api.adminSaveSettings(
                    accessToken = token,
                    passphrase = adminPassphrase.value,
                    settings = updated,
                    newGlobalApiKey = newGlobalApiKey,
                    includeStepLimits = includeStepLimits,
                )
            }.onSuccess {
                showToast("Remote settings saved")
                loadAdminAll()
                refreshAccountData()
            }.onFailure { showToast(it.message ?: "Failed to save settings") }
            adminBusy = false
        }
    }

    fun adminSendNotification(
        targetUserId: String?,
        targetEmail: String?,
        title: String,
        body: String,
        severity: String,
        actionUrl: String = "",
        expiresInHours: Int = 0,
    ) {
        viewModelScope.launch {
            adminBusy = true
            runCatching {
                val token = validAccessToken()
                api.adminSendNotification(
                    accessToken = token,
                    passphrase = adminPassphrase.value,
                    targetUserId = targetUserId,
                    targetEmail = targetEmail,
                    title = title,
                    body = body,
                    severity = severity,
                    actionUrl = actionUrl,
                    expiresInHours = expiresInHours,
                )
            }.onSuccess {
                val scopeLabel = if (targetUserId.isNullOrBlank() && targetEmail.isNullOrBlank()) "all users" else (targetEmail?.ifBlank { "user" } ?: "user")
                showToast("Notification sent to $scopeLabel")
                loadAdminAll()
                refreshAccountData()
            }.onFailure { showToast(it.message ?: "Failed to send notification") }
            adminBusy = false
        }
    }

    fun adminDeleteNotification(id: String) {
        viewModelScope.launch {
            runCatching {
                val token = validAccessToken()
                api.adminDeleteNotification(token, adminPassphrase.value, id)
            }.onSuccess {
                showToast("Notification deleted")
                loadAdminAll()
                refreshAccountData()
            }.onFailure { showToast(it.message ?: "Delete failed") }
        }
    }

    fun adminPublishAnnouncement(id: String?, title: String, body: String, severity: String, isActive: Boolean) {
        viewModelScope.launch {
            runCatching {
                val token = validAccessToken()
                api.adminSaveAnnouncement(token, adminPassphrase.value, id, title, body, severity, isActive)
            }.onSuccess {
                showToast("Announcement saved")
                loadAdminAll()
                refreshAccountData()
            }.onFailure { showToast(it.message ?: "Failed to save announcement") }
        }
    }

    fun adminDeleteAnnouncement(id: String) {
        viewModelScope.launch {
            runCatching {
                val token = validAccessToken()
                api.adminDeleteAnnouncement(token, adminPassphrase.value, id)
            }.onSuccess {
                showToast("Announcement deleted")
                loadAdminAll()
                refreshAccountData()
            }.onFailure { showToast(it.message ?: "Delete failed") }
        }
    }

    private fun defaultFallbackModels() = listOf(
        ModelInfo("openmi-default", "Openmi Default", 128_000, 1.0, 3, false),
        ModelInfo("openai/gpt-4o-mini", "GPT-4o Mini", 128_000, 1.0, 2, false),
        ModelInfo("openai/gpt-4o", "GPT-4o", 128_000, 8.0, 3, true),
        ModelInfo("anthropic/claude-3.5-sonnet", "Claude 3.5 Sonnet", 200_000, 10.0, 3, true),
    )
}
