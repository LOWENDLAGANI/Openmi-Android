package com.minetallest.openmi.remote

import kotlinx.serialization.Serializable
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject

/**
 * A paired Openmi CLI server saved locally on this phone.
 * Stored encrypted via Android Keystore AES-256-GCM in [com.minetallest.openmi.data.SettingsStore]
 * so closing the app or restarting the PC never requires re-pairing.
 */
@Serializable
data class PairedComputer(
    val id: String,
    val name: String,
    /** Ordered candidate base URLs (static Tailscale/Cloudflare URL first, then LAN / OpenTunnel URLs). */
    val urls: List<String>,
    /** Most recently reachable base URL. */
    val activeUrl: String,
    /** Persistent signed session token (or server password) accepted by the CLI server via Basic Auth. */
    val sessionToken: String,
    val serverVersion: String = "",
    val lastDirectory: String = "",
    val pairedAtMs: Long = System.currentTimeMillis(),
    val lastConnectedAtMs: Long = System.currentTimeMillis(),
    /** Stable desktop device ID used for Openmi Cloud Cloudflare Tunnel URL auto-reconnect. */
    val deviceId: String = "",
) {
    val displayUrl: String
        get() = activeUrl.removePrefix("https://").removePrefix("http://").trimEnd('/')
}

/** Parsed result of a scanned QR code, pasted pairing link, deep link, or manual entry. */
data class ParsedPairingInput(
    val urls: List<String>,
    val code: String? = null,
    val password: String? = null,
    val suggestedName: String? = null,
    val deviceId: String? = null,
)

enum class RemoteConnectionState {
    DISCONNECTED,
    CONNECTING,
    CONNECTED,
    RECONNECTING,
    ERROR,
}

data class RemoteServerInfo(
    val version: String,
    val pid: Int,
    val hostname: String?,
    val urls: List<String>,
    val persistentPty: Boolean = false,
    val deviceId: String? = null,
)

data class RemoteLocationInfo(
    val directory: String,
    val projectId: String = "",
    val projectCanonical: String = "",
)

data class RemoteProjectInfo(
    val id: String,
    val canonical: String,
    val name: String? = null,
    val vcs: String? = null,
) {
    val displayName: String
        get() = name?.takeIf { it.isNotBlank() }
            ?: canonical.trimEnd('/', '\\').substringAfterLast('/').substringAfterLast('\\').ifBlank { canonical }
}

data class RemoteModelRef(
    val providerId: String,
    val id: String,
    val variant: String? = null,
) {
    val displayKey: String
        get() = buildString {
            append(providerId)
            append('/')
            append(id)
            if (!variant.isNullOrBlank()) {
                append('#')
                append(variant)
            }
        }
}

data class RemoteModelInfo(
    val id: String,
    val modelId: String,
    val providerId: String,
    val name: String,
    val status: String = "active",
    val enabled: Boolean = true,
    val contextLimit: Int = 200_000,
    val variants: List<String> = emptyList(),
)

data class RemoteAgentInfo(
    val id: String,
    val name: String,
    val description: String = "",
    val mode: String = "primary",
    val hidden: Boolean = false,
)

data class RemoteCommandInfo(
    val name: String,
    val description: String = "",
)

data class RemoteMcpServer(
    val name: String,
    val title: String? = null,
    val status: String = "unknown",
    val error: String? = null,
) {
    val isConnected: Boolean get() = status.equals("connected", ignoreCase = true)
}

data class RemoteSkillInfo(
    val id: String,
    val name: String,
    val description: String = "",
    val path: String = "",
)

data class RemoteSessionInfo(
    val id: String,
    val title: String,
    val directory: String,
    val projectId: String = "",
    val agent: String? = null,
    val model: RemoteModelRef? = null,
    val costUsd: Double = 0.0,
    val inputTokens: Long = 0L,
    val outputTokens: Long = 0L,
    val outcome: String? = null,
    val createdMs: Long = 0L,
    val updatedMs: Long = 0L,
    val isBusy: Boolean = false,
    val parentId: String? = null,
) {
    val displayTitle: String
        get() = title.ifBlank { "Session ${id.takeLast(6)}" }
}

sealed interface RemoteMessagePart {
    data class Text(val ordinal: Int, val text: String) : RemoteMessagePart
    data class Reasoning(val ordinal: Int, val text: String) : RemoteMessagePart
    data class ToolCall(
        val id: String,
        val name: String,
        val status: String, // streaming | running | completed | error
        val inputSummary: String = "",
        val outputSummary: String = "",
        val errorMessage: String? = null,
    ) : RemoteMessagePart
}

data class RemoteChatMessage(
    val id: String,
    val type: String, // user | assistant | shell | skill | system | synthetic | compaction
    val text: String = "",
    val parts: List<RemoteMessagePart> = emptyList(),
    val agent: String? = null,
    val model: RemoteModelRef? = null,
    val error: String? = null,
    val shellCommand: String? = null,
    val shellStatus: String? = null,
    val shellExitCode: Int? = null,
    val shellOutput: String? = null,
    val costUsd: Double? = null,
    val inputTokens: Long? = null,
    val outputTokens: Long? = null,
    val createdMs: Long = System.currentTimeMillis(),
    val isStreaming: Boolean = false,
)

data class RemotePermissionRequest(
    val id: String,
    val sessionId: String,
    val action: String,
    val resources: List<String>,
    val message: String? = null,
    val metadataSummary: String? = null,
)

data class RemoteFormOption(
    val value: String,
    val label: String,
    val description: String? = null,
)

data class RemoteFormField(
    val key: String,
    val type: String, // string | number | integer | boolean | multiselect | external
    val title: String? = null,
    val description: String? = null,
    val required: Boolean = false,
    val placeholder: String? = null,
    val defaultValue: String? = null,
    val defaultBool: Boolean? = null,
    val defaultList: List<String> = emptyList(),
    val options: List<RemoteFormOption> = emptyList(),
    val allowCustom: Boolean = false,
    val externalUrl: String? = null,
)

data class RemoteFormInfo(
    val id: String,
    val sessionId: String,
    val title: String,
    val fields: List<RemoteFormField>,
)

data class RemoteFileEntry(
    val path: String,
    val type: String, // file | directory
) {
    val isDirectory: Boolean get() = type == "directory"
    val name: String get() = path.trimEnd('/', '\\').substringAfterLast('/').substringAfterLast('\\').ifBlank { path }
}

data class RemoteVcsInfo(
    val provider: String? = null,
    val currentBranch: String? = null,
    val defaultBranch: String? = null,
)

data class RemoteVcsFileStatus(
    val file: String,
    val additions: Int = 0,
    val deletions: Int = 0,
    val status: String = "modified", // added | deleted | modified
)

data class RemoteFileDiff(
    val file: String,
    val patch: String,
    val additions: Int = 0,
    val deletions: Int = 0,
    val status: String = "modified",
)

data class RemotePtyInfo(
    val id: String,
    val title: String,
    val command: String = "",
    val cwd: String = "",
    val status: String = "running",
    val pid: Int = 0,
    val exitCode: Int? = null,
)

data class RemoteSseEvent(
    val id: String,
    val type: String,
    val locationDirectory: String? = null,
    val data: JsonObject,
    val raw: JsonElement,
)
