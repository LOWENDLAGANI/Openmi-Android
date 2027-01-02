package com.minetallest.openmi.data

import android.content.Context
import android.content.SharedPreferences
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.util.Base64
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import java.security.KeyStore
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

@Serializable
data class PendingOAuthPkce(
    val codeVerifier: String,
    val state: String,
    val createdAtMs: Long,
)

class SettingsStore(context: Context) {
    private val prefs: SharedPreferences =
        context.getSharedPreferences("openmi_store_v1", Context.MODE_PRIVATE)

    private val securePrefs: SharedPreferences =
        context.getSharedPreferences("openmi_secure_store_v1", Context.MODE_PRIVATE)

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

    private val _adminPassphrase = MutableStateFlow(loadAdminPassphrase())
    val adminPassphrase: StateFlow<String> = _adminPassphrase.asStateFlow()

    private val _pairedComputers = MutableStateFlow(loadPairedComputers())
    val pairedComputers: StateFlow<List<com.minetallest.openmi.remote.PairedComputer>> = _pairedComputers.asStateFlow()

    private val _localByokProviders = MutableStateFlow(loadLocalByokProviders())
    val localByokProviders: StateFlow<List<LocalByokProvider>> = _localByokProviders.asStateFlow()

    fun updateSettings(transform: (AppSettings) -> AppSettings) {
        val next = transform(_settings.value)
        _settings.value = next
        prefs.edit().putString(KEY_SETTINGS, json.encodeToString(AppSettings.serializer(), next)).apply()
    }

    @Synchronized
    fun saveLocalByokProviders(list: List<LocalByokProvider>) {
        val capped = list.take(50)
        _localByokProviders.value = capped
        writeSecret(
            KEY_LOCAL_BYOK_PROVIDERS,
            json.encodeToString(
                kotlinx.serialization.builtins.ListSerializer(LocalByokProvider.serializer()),
                capped,
            ),
        )
    }

    @Synchronized
    fun upsertLocalByokProvider(provider: LocalByokProvider) {
        val next = listOf(provider) + _localByokProviders.value.filterNot { it.id == provider.id }
        saveLocalByokProviders(next)
    }

    @Synchronized
    fun removeLocalByokProvider(id: String) {
        saveLocalByokProviders(_localByokProviders.value.filterNot { it.id == id })
    }

    fun findLocalByokForModel(modelId: String): Pair<LocalByokProvider, String>? {
        val trimmed = modelId.trim()
        if (trimmed.isEmpty()) return null
        val enabled = _localByokProviders.value.filter { it.enabled && it.baseUrl.isNotBlank() }
        // Exact prefix match `local:<providerId>:<model>` or `<providerId>/<model>`
        if (trimmed.startsWith("local:")) {
            val parts = trimmed.removePrefix("local:").split(":", limit = 2)
            if (parts.size == 2) {
                val prov = enabled.firstOrNull { it.id.equals(parts[0], ignoreCase = true) }
                if (prov != null) return prov to parts[1]
            }
        }
        for (prov in enabled) {
            val exact = prov.models.firstOrNull { it.equals(trimmed, ignoreCase = true) }
            if (exact != null) return prov to exact
            if (trimmed.startsWith("${prov.id}/", ignoreCase = true)) {
                val stripped = trimmed.substringAfter('/')
                if (stripped.isNotBlank()) return prov to stripped
            }
        }
        return null
    }

    @Synchronized
    fun savePairedComputers(list: List<com.minetallest.openmi.remote.PairedComputer>) {
        val capped = list.take(20)
        _pairedComputers.value = capped
        writeSecret(
            KEY_PAIRED_COMPUTERS,
            json.encodeToString(
                kotlinx.serialization.builtins.ListSerializer(com.minetallest.openmi.remote.PairedComputer.serializer()),
                capped,
            ),
        )
    }

    @Synchronized
    fun upsertPairedComputer(computer: com.minetallest.openmi.remote.PairedComputer) {
        val next = listOf(computer) + _pairedComputers.value.filterNot { it.id == computer.id }
        savePairedComputers(next)
    }

    @Synchronized
    fun removePairedComputer(id: String) {
        val next = _pairedComputers.value.filterNot { it.id == id }
        savePairedComputers(next)
        if (_settings.value.activeRemoteComputerId == id) {
            updateSettings { it.copy(activeRemoteComputerId = "") }
        }
    }

    fun saveSession(session: AuthSession) {
        _session.value = session
        writeSecret(KEY_SESSION, json.encodeToString(AuthSession.serializer(), session))
        if (prefs.contains(KEY_SESSION)) {
            prefs.edit().remove(KEY_SESSION).apply()
        }
    }

    fun clearSession() {
        _session.value = AuthSession()
        securePrefs.edit().remove(KEY_SESSION).apply()
        if (prefs.contains(KEY_SESSION)) {
            prefs.edit().remove(KEY_SESSION).apply()
        }
    }

    fun saveAdminPassphrase(passphrase: String) {
        _adminPassphrase.value = passphrase
        if (passphrase.isBlank()) {
            securePrefs.edit().remove(KEY_ADMIN_PASS).apply()
        } else {
            writeSecret(KEY_ADMIN_PASS, passphrase)
        }
        if (prefs.contains(KEY_ADMIN_PASS)) {
            prefs.edit().remove(KEY_ADMIN_PASS).apply()
        }
    }

    fun savePendingOAuth(pending: PendingOAuthPkce) {
        writeSecret(KEY_PENDING_OAUTH, json.encodeToString(PendingOAuthPkce.serializer(), pending))
    }

    fun consumePendingOAuth(): PendingOAuthPkce? {
        val raw = readSecret(KEY_PENDING_OAUTH)
        securePrefs.edit().remove(KEY_PENDING_OAUTH).apply()
        if (raw.isNullOrBlank()) return null
        return runCatching { json.decodeFromString(PendingOAuthPkce.serializer(), raw) }.getOrNull()
    }

    fun saveConversations(list: List<ChatConversation>, persist: Boolean = true) {
        val capped = list.take(40)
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
        val capped = transform(_conversations.value).take(40)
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
        val encrypted = readSecret(KEY_SESSION)
        if (!encrypted.isNullOrBlank()) {
            return runCatching { json.decodeFromString(AuthSession.serializer(), encrypted) }.getOrDefault(AuthSession())
        }
        // One-time transparent migration from legacy plaintext SharedPreferences
        val legacy = prefs.getString(KEY_SESSION, null) ?: return AuthSession()
        val parsed = runCatching { json.decodeFromString(AuthSession.serializer(), legacy) }.getOrDefault(AuthSession())
        if (parsed.isSignedIn) {
            writeSecret(KEY_SESSION, legacy)
        }
        prefs.edit().remove(KEY_SESSION).apply()
        return parsed
    }

    private fun loadAdminPassphrase(): String {
        val encrypted = readSecret(KEY_ADMIN_PASS)
        if (encrypted != null) return encrypted
        val legacy = prefs.getString(KEY_ADMIN_PASS, null) ?: return ""
        if (legacy.isNotBlank()) {
            writeSecret(KEY_ADMIN_PASS, legacy)
        }
        prefs.edit().remove(KEY_ADMIN_PASS).apply()
        return legacy
    }

    private fun loadConversations(): List<ChatConversation> {
        val raw = prefs.getString(KEY_CONVERSATIONS, null) ?: return emptyList()
        return runCatching {
            json.decodeFromString(kotlinx.serialization.builtins.ListSerializer(ChatConversation.serializer()), raw)
        }.getOrDefault(emptyList())
    }

    private fun loadPairedComputers(): List<com.minetallest.openmi.remote.PairedComputer> {
        val encrypted = readSecret(KEY_PAIRED_COMPUTERS) ?: return emptyList()
        return runCatching {
            json.decodeFromString(
                kotlinx.serialization.builtins.ListSerializer(com.minetallest.openmi.remote.PairedComputer.serializer()),
                encrypted,
            )
        }.getOrDefault(emptyList())
    }

    private fun loadLocalByokProviders(): List<LocalByokProvider> {
        val encrypted = readSecret(KEY_LOCAL_BYOK_PROVIDERS) ?: return emptyList()
        return runCatching {
            json.decodeFromString(
                kotlinx.serialization.builtins.ListSerializer(LocalByokProvider.serializer()),
                encrypted,
            )
        }.getOrDefault(emptyList())
    }

    // ==================== Android Keystore AES-256-GCM ====================

    private fun getOrCreateMasterKey(): SecretKey {
        val ks = KeyStore.getInstance(ANDROID_KEYSTORE).apply { load(null) }
        val existing = ks.getKey(KEYSTORE_ALIAS, null) as? SecretKey
        if (existing != null) return existing
        val keyGen = KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, ANDROID_KEYSTORE)
        val spec = KeyGenParameterSpec.Builder(
            KEYSTORE_ALIAS,
            KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT,
        )
            .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
            .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
            .setKeySize(256)
            .build()
        keyGen.init(spec)
        return keyGen.generateKey()
    }

    private fun writeSecret(key: String, plaintext: String) {
        val cipher = Cipher.getInstance(AES_GCM_TRANSFORMATION)
        cipher.init(Cipher.ENCRYPT_MODE, getOrCreateMasterKey())
        val iv = cipher.iv // 12 bytes
        val ciphertext = cipher.doFinal(plaintext.toByteArray(Charsets.UTF_8))
        val combined = ByteArray(iv.size + ciphertext.size)
        System.arraycopy(iv, 0, combined, 0, iv.size)
        System.arraycopy(ciphertext, 0, combined, iv.size, ciphertext.size)
        val encoded = ENC_PREFIX + Base64.encodeToString(combined, Base64.NO_WRAP)
        securePrefs.edit().putString(key, encoded).apply()
    }

    private fun readSecret(key: String): String? {
        val stored = securePrefs.getString(key, null) ?: return null
        if (!stored.startsWith(ENC_PREFIX)) return null
        return runCatching {
            val combined = Base64.decode(stored.removePrefix(ENC_PREFIX), Base64.NO_WRAP)
            if (combined.size <= GCM_IV_LENGTH) return null
            val iv = combined.copyOfRange(0, GCM_IV_LENGTH)
            val ciphertext = combined.copyOfRange(GCM_IV_LENGTH, combined.size)
            val cipher = Cipher.getInstance(AES_GCM_TRANSFORMATION)
            cipher.init(Cipher.DECRYPT_MODE, getOrCreateMasterKey(), GCMParameterSpec(GCM_TAG_BITS, iv))
            String(cipher.doFinal(ciphertext), Charsets.UTF_8)
        }.getOrNull()
    }

    fun getOrCreateVisitorId(): String {
        val existing = prefs.getString(KEY_VISITOR_ID, null)?.trim().orEmpty()
        if (existing.isNotEmpty()) return existing
        val generated = java.util.UUID.randomUUID().toString().replace("-", "").take(24)
        prefs.edit().putString(KEY_VISITOR_ID, generated).apply()
        return generated
    }

    companion object {
        private const val ANDROID_KEYSTORE = "AndroidKeyStore"
        private const val KEYSTORE_ALIAS = "openmi_prefs_aes256_gcm_v1"
        private const val AES_GCM_TRANSFORMATION = "AES/GCM/NoPadding"
        private const val GCM_IV_LENGTH = 12
        private const val GCM_TAG_BITS = 128
        private const val ENC_PREFIX = "enc_v1:"

        private const val KEY_SETTINGS = "app_settings_json"
        private const val KEY_SESSION = "auth_session_json"
        private const val KEY_CONVERSATIONS = "conversations_json"
        private const val KEY_ADMIN_PASS = "admin_passphrase"
        private const val KEY_PENDING_OAUTH = "pending_oauth_pkce_json"
        private const val KEY_VISITOR_ID = "analytics_visitor_id"
        private const val KEY_PAIRED_COMPUTERS = "paired_computers_json"
        private const val KEY_LOCAL_BYOK_PROVIDERS = "local_byok_providers_json"
    }
}
