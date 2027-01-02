package com.minetallest.openmi.data

enum class WhatsNewCategory(val label: String) {
    NEW("New"),
    IMPROVED("Improved"),
    FIXED("Fixed"),
}

data class WhatsNewItem(
    val title: String,
    val description: String,
    val category: WhatsNewCategory = WhatsNewCategory.NEW,
    val iconKey: String = "sparkle",
)

data class WhatsNewRelease(
    val version: String,
    val title: String,
    val subtitle: String,
    val items: List<WhatsNewItem>,
)

/**
 * Bundled, offline-ready release notes for Openmi Android.
 * Keep the newest release first so upgrades and fresh installs always display the latest highlights.
 */
object WhatsNewCatalog {

    val releases: List<WhatsNewRelease> = listOf(
        WhatsNewRelease(
            version = "2.1.1-test",
            title = "Direct Local BYOK, Persistent Shell & Activity Columns",
            subtitle = "On-device provider calls with 200+ models.dev providers, collapsible AI step columns, persistent shell sessions, and worker subagents.",
            items = listOf(
                WhatsNewItem(
                    title = "Direct Local BYOK & models.dev Catalog",
                    description = "Connect directly from your device to OpenAI, Anthropic, Gemini, Groq, OpenRouter, DeepSeek, Ollama, or custom endpoints with zero cloud middleman, backed by 200+ providers from models.dev.",
                    category = WhatsNewCategory.NEW,
                    iconKey = "key",
                ),
                WhatsNewItem(
                    title = "Persistent Linux Shell",
                    description = "The embedded Termux shell now keeps your working directory and environment state across commands for faster, more reliable multi-step workflows.",
                    category = WhatsNewCategory.NEW,
                    iconKey = "terminal",
                ),
                WhatsNewItem(
                    title = "Worker Subagents & Harness Fixes",
                    description = "Upgraded worker subagent orchestration, built-in tool schemas, and context compaction fixes make long multi-step coding tasks more reliable.",
                    category = WhatsNewCategory.IMPROVED,
                    iconKey = "agent",
                ),
                WhatsNewItem(
                    title = "Expandable Tool & Thinking Columns",
                    description = "Consecutive AI thinking and tool steps in both local and remote chats are now grouped into clean, expandable activity columns.",
                    category = WhatsNewCategory.NEW,
                    iconKey = "layers",
                ),
                WhatsNewItem(
                    title = "Streamlined BYOK Providers",
                    description = "Removed the legacy Free API section from BYOK providers so managing your own API keys and endpoints is cleaner and simpler.",
                    category = WhatsNewCategory.IMPROVED,
                    iconKey = "tune",
                ),
                WhatsNewItem(
                    title = "Live Presence & Richer Usage Insights",
                    description = "Added optional live presence, Cloud vs BYOK metadata, turn outcomes, and feature tracking — fully controlled by the analytics toggle in Settings.",
                    category = WhatsNewCategory.IMPROVED,
                    iconKey = "shield",
                ),
            ),
        ),
        WhatsNewRelease(
            version = "2.0.4",
            title = "Remote PC Control, What's New & Safeguards",
            subtitle = "Pair your desktop CLI in seconds, see release highlights on every update, and stay protected on the latest build.",
            items = listOf(
                WhatsNewItem(
                    title = "QR-First Remote PC Control",
                    description = "Run `openmi remote` on your computer and scan the QR code to control your desktop workspace, chat, and terminal from Android.",
                    category = WhatsNewCategory.NEW,
                    iconKey = "remote",
                ),
                WhatsNewItem(
                    title = "What's New Release Highlights",
                    description = "Automatically see what changed the first time you open a new version, or reopen this sheet anytime from Settings or About.",
                    category = WhatsNewCategory.NEW,
                    iconKey = "sparkle",
                ),
                WhatsNewItem(
                    title = "Automatic Crash & Bug Diagnostics",
                    description = "Silent, deduplicated bug reporting helps us catch and fix stability issues faster without interrupting your flow.",
                    category = WhatsNewCategory.NEW,
                    iconKey = "bug",
                ),
                WhatsNewItem(
                    title = "Version Gate & Starter Quota Status",
                    description = "Clearer starter quota status reporting and startup version checks keep your client in sync with Openmi Cloud.",
                    category = WhatsNewCategory.IMPROVED,
                    iconKey = "shield",
                ),
            ),
        ),
        WhatsNewRelease(
            version = "2.0.3",
            title = "100 MB Streaming Attachments & Analytics",
            subtitle = "Larger file uploads with hardened HTTP headers and optional usage insights.",
            items = listOf(
                WhatsNewItem(
                    title = "100 MB Streaming Attachments",
                    description = "Upload larger files and media with hardened HTTP headers and memory-safe streaming transfers.",
                    category = WhatsNewCategory.IMPROVED,
                    iconKey = "upload",
                ),
                WhatsNewItem(
                    title = "Optional Usage Analytics",
                    description = "Privacy-respecting platform and model stats with a one-tap opt-out toggle in Settings.",
                    category = WhatsNewCategory.NEW,
                    iconKey = "shield",
                ),
            ),
        ),
        WhatsNewRelease(
            version = "2.0.2",
            title = "Reliable Updates & Usage Insights",
            subtitle = "Smoother in-app updates even when GitHub API rate limits hit.",
            items = listOf(
                WhatsNewItem(
                    title = "Rate-Limit-Proof Updater",
                    description = "Automatically falls back to the GitHub release web endpoint if the API returns 403.",
                    category = WhatsNewCategory.FIXED,
                    iconKey = "update",
                ),
                WhatsNewItem(
                    title = "Optional Usage Analytics",
                    description = "Privacy-respecting platform and model stats with a one-tap opt-out toggle in Settings.",
                    category = WhatsNewCategory.NEW,
                    iconKey = "shield",
                ),
            ),
        ),
        WhatsNewRelease(
            version = "2.0.1",
            title = "Unlimited Sessions",
            subtitle = "No artificial message caps or turn limits.",
            items = listOf(
                WhatsNewItem(
                    title = "Removed Chat & Turn Caps",
                    description = "Keep long coding sessions going without hitting chat message caps or AI turn limits.",
                    category = WhatsNewCategory.IMPROVED,
                    iconKey = "bolt",
                ),
            ),
        ),
        WhatsNewRelease(
            version = "2.0.0",
            title = "Native Termux Runtime",
            subtitle = "Full on-device Linux environment with smart token-budget context compaction.",
            items = listOf(
                WhatsNewItem(
                    title = "Native Termux Linux",
                    description = "Run real Linux toolchains directly on your Android device with background dev-pack setup.",
                    category = WhatsNewCategory.NEW,
                    iconKey = "terminal",
                ),
                WhatsNewItem(
                    title = "Token-Budget Context Compaction",
                    description = "Automatically compacts long conversation histories to preserve context while saving tokens.",
                    category = WhatsNewCategory.NEW,
                    iconKey = "compact",
                ),
            ),
        ),
    )

    fun normalizeVersion(raw: String): String =
        raw.trim().removePrefix("v").removePrefix("V").trim()

    /**
     * Returns true the first time a user opens a given app version (including fresh installs
     * where [lastSeenVersion] is blank, as well as upgrades from any older version).
     */
    fun shouldShowWhatsNew(currentVersion: String, lastSeenVersion: String): Boolean {
        val current = normalizeVersion(currentVersion)
        if (current.isBlank()) return false
        val seen = normalizeVersion(lastSeenVersion)
        return current != seen
    }

    /**
     * Returns the bundled release notes matching [currentVersion], or falls back to the
     * newest bundled release tagged with [currentVersion] so future bumps always render cleanly.
     */
    fun releaseForVersion(currentVersion: String): WhatsNewRelease {
        val normalized = normalizeVersion(currentVersion)
        releases.firstOrNull { normalizeVersion(it.version) == normalized }?.let { return it }
        val latest = releases.first()
        return if (normalized.isBlank()) latest else latest.copy(version = normalized)
    }

    /** Returns older bundled releases for optional browsing inside the What's New sheet. */
    fun earlierReleases(currentVersion: String): List<WhatsNewRelease> {
        val active = releaseForVersion(currentVersion)
        val activeNorm = normalizeVersion(active.version)
        return releases.filterNot { normalizeVersion(it.version) == activeNorm }
    }
}
