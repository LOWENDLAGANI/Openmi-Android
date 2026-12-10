package com.minetallest.openmi.data

import android.content.Context
import android.content.SharedPreferences
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.serialization.json.Json

class SettingsStore(context: Context) {
    private val prefs: SharedPreferences =
        context.getSharedPreferences("openmi_store_v1", Context.MODE_PRIVATE)

    private val json = Json {
        ignoreUnknownKeys = true
        encodeDefaults = true
        coerceInputValues = true
    }

    private val _settings = MutableStateFlow(loadSettings())
    val settings: StateFlow<AppSettings> = _settings.asStateFlow()

    private val _session = MutableStateFlow(loadSession())
    val session: StateFlow<AuthSession> = _session.asStateFlow()

    private val _conversations = MutableStateFlow(loadConversations())
    val conversations: StateFlow<List<ChatConversation>> = _conversations.asStateFlow()

    private val _adminPassphrase = MutableStateFlow(prefs.getString(KEY_ADMIN_PASS, "") ?: "")
    val adminPassphrase: StateFlow<String> = _adminPassphrase.asStateFlow()

    fun updateSettings(transform: (AppSettings) -> AppSettings) {
        val next = transform(_settings.value)
        _settings.value = next
        prefs.edit().putString(KEY_SETTINGS, json.encodeToString(AppSettings.serializer(), next)).apply()
    }

    fun saveSession(session: AuthSession) {
        _session.value = session
        prefs.edit().putString(KEY_SESSION, json.encodeToString(AuthSession.serializer(), session)).apply()
    }

    fun clearSession() {
        _session.value = AuthSession()
        prefs.edit().remove(KEY_SESSION).apply()
    }

    fun saveAdminPassphrase(passphrase: String) {
        _adminPassphrase.value = passphrase
        prefs.edit().putString(KEY_ADMIN_PASS, passphrase).apply()
    }

    fun saveConversations(list: List<ChatConversation>, persist: Boolean = true) {
        val capped = list.take(40).map { conv ->
            conv.copy(messages = conv.messages.takeLast(80))
        }
        _conversations.value = capped
        if (persist) {
            persistConversations(capped)
        }
    }

    @Synchronized
    fun updateConversations(
        persist: Boolean = true,
        transform: (List<ChatConversation>) -> List<ChatConversation>,
    ) {
        val capped = transform(_conversations.value).take(40).map { conv ->
            conv.copy(messages = conv.messages.takeLast(80))
        }
        _conversations.value = capped
        if (persist) {
            persistConversations(capped)
        }
    }

    private fun persistConversations(list: List<ChatConversation>) {
        // Strip transient streaming/running flags before writing to disk
        val persisted = list.map { conv ->
            conv.copy(
                messages = conv.messages.map { m ->
                    m.copy(
                        isStreaming = false,
                        tools = m.tools.map { t -> if (t.isRunning) t.copy(isRunning = false) else t },
                    )
                },
            )
        }
        prefs.edit()
            .putString(
                KEY_CONVERSATIONS,
                json.encodeToString(kotlinx.serialization.builtins.ListSerializer(ChatConversation.serializer()), persisted),
            )
            .apply()
    }

    private fun loadSettings(): AppSettings {
        val raw = prefs.getString(KEY_SETTINGS, null) ?: return AppSettings()
        return runCatching { json.decodeFromString(AppSettings.serializer(), raw) }.getOrDefault(AppSettings())
    }

    private fun loadSession(): AuthSession {
        val raw = prefs.getString(KEY_SESSION, null) ?: return AuthSession()
        return runCatching { json.decodeFromString(AuthSession.serializer(), raw) }.getOrDefault(AuthSession())
    }

    private fun loadConversations(): List<ChatConversation> {
        val raw = prefs.getString(KEY_CONVERSATIONS, null) ?: return emptyList()
        return runCatching {
            json.decodeFromString(kotlinx.serialization.builtins.ListSerializer(ChatConversation.serializer()), raw)
        }.getOrDefault(emptyList())
    }

    companion object {
        private const val KEY_SETTINGS = "app_settings_json"
        private const val KEY_SESSION = "auth_session_json"
        private const val KEY_CONVERSATIONS = "conversations_json"
        private const val KEY_ADMIN_PASS = "admin_passphrase"
    }
}
