package com.minetallest.openmi.data

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import okhttp3.OkHttpClient
import okhttp3.Request
import java.io.File
import java.util.concurrent.TimeUnit

@Serializable
data class CatalogModelSpec(
    val id: String,
    val name: String,
    val providerId: String,
    val contextWindow: Int = 128_000,
    val maxOutput: Int = 16_384,
    val reasoning: Boolean = false,
    val toolCall: Boolean = true,
    val vision: Boolean = false,
)

@Serializable
data class CatalogProviderSpec(
    val id: String,
    val name: String,
    val apiUrl: String = "",
    val apiFormat: String = "openai", // "openai" | "anthropic"
    val models: List<CatalogModelSpec> = emptyList(),
)

@Serializable
private data class CachedCatalogPayload(
    val fetchedAtMs: Long,
    val providers: List<CatalogProviderSpec>,
)

/**
 * Discovers 200+ model providers and real model context windows directly from https://models.dev/api.json
 * with 24-hour on-device caching and a built-in modern model spec lookup table.
 */
object ModelsDevCatalog {
    const val MODELS_DEV_API_URL = "https://models.dev/api.json"
    private const val CACHE_TTL_MS = 24L * 60L * 60L * 1000L

    private val json = Json {
        ignoreUnknownKeys = true
        encodeDefaults = true
    }

    private val http = OkHttpClient.Builder()
        .connectTimeout(10, TimeUnit.SECONDS)
        .readTimeout(15, TimeUnit.SECONDS)
        .build()

    @Volatile
    private var memoryCache: CachedCatalogPayload? = null

    private data class BuiltinSpec(val regex: Regex, val contextWindow: Int, val maxOutput: Int)

    private val BUILTIN_SPECS = listOf(
        BuiltinSpec(Regex("""^gemini-2\.5|^gemini-3\.""", RegexOption.IGNORE_CASE), 1_048_576, 65_536),
        BuiltinSpec(Regex("""^gemini-2\.0|^gemini-1\.5""", RegexOption.IGNORE_CASE), 1_048_576, 8_192),
        BuiltinSpec(Regex("""^claude-4|^claude-(?:sonnet|opus|haiku)-4""", RegexOption.IGNORE_CASE), 200_000, 64_000),
        BuiltinSpec(Regex("""^claude-3-[57]-""", RegexOption.IGNORE_CASE), 200_000, 8_192),
        BuiltinSpec(Regex("""^gpt-5|^o3|^o4""", RegexOption.IGNORE_CASE), 400_000, 128_000),
        BuiltinSpec(Regex("""^gpt-4\.1""", RegexOption.IGNORE_CASE), 1_047_576, 32_768),
        BuiltinSpec(Regex("""^gpt-4o""", RegexOption.IGNORE_CASE), 128_000, 16_384),
        BuiltinSpec(Regex("""^o1""", RegexOption.IGNORE_CASE), 200_000, 100_000),
        BuiltinSpec(Regex("""^deepseek-(?:chat|reasoner|v3|v4|r1)""", RegexOption.IGNORE_CASE), 128_000, 16_384),
        BuiltinSpec(Regex("""^qwen3|^qwen-?2\.5-coder""", RegexOption.IGNORE_CASE), 131_072, 16_384),
        BuiltinSpec(Regex("""^llama-?3\.[123]|^llama-?4""", RegexOption.IGNORE_CASE), 128_000, 16_384),
        BuiltinSpec(Regex("""^grok-[34]""", RegexOption.IGNORE_CASE), 256_000, 32_768),
        BuiltinSpec(Regex("""^mistral-large|^codestral""", RegexOption.IGNORE_CASE), 128_000, 16_384),
        BuiltinSpec(Regex("""gpt-oss-120b|gpt-oss-20b""", RegexOption.IGNORE_CASE), 131_072, 32_768),
        BuiltinSpec(Regex(""":(?:1\.5b|3b|4b|7b|8b)\b""", RegexOption.IGNORE_CASE), 32_768, 8_192),
    )

    fun lookupBuiltinContextWindow(modelId: String): Int? {
        val cleaned = modelId.substringAfterLast('/')
        return BUILTIN_SPECS.firstOrNull {
            it.regex.containsMatchIn(modelId) || it.regex.containsMatchIn(cleaned)
        }?.contextWindow
    }

    fun lookupBuiltinMaxOutput(modelId: String): Int? {
        val cleaned = modelId.substringAfterLast('/')
        return BUILTIN_SPECS.firstOrNull {
            it.regex.containsMatchIn(modelId) || it.regex.containsMatchIn(cleaned)
        }?.maxOutput
    }

    fun loadCached(cacheFile: File?): List<CatalogProviderSpec> {
        memoryCache?.let { return it.providers }
        if (cacheFile == null || !cacheFile.isFile) return emptyList()
        return runCatching {
            val parsed = json.decodeFromString(CachedCatalogPayload.serializer(), cacheFile.readText())
            memoryCache = parsed
            parsed.providers
        }.getOrDefault(emptyList())
    }

    suspend fun getProviders(cacheFile: File?, forceRefresh: Boolean = false): List<CatalogProviderSpec> =
        withContext(Dispatchers.IO) {
            val cached = loadCached(cacheFile)
            val mem = memoryCache
            val isFresh = !forceRefresh &&
                mem != null &&
                cached.isNotEmpty() &&
                (System.currentTimeMillis() - mem.fetchedAtMs) < CACHE_TTL_MS
            if (isFresh) return@withContext cached

            runCatching {
                val req = Request.Builder()
                    .url(MODELS_DEV_API_URL)
                    .header("Accept", "application/json")
                    .get()
                    .build()
                http.newCall(req).execute().use { resp ->
                    if (!resp.isSuccessful) return@use cached
                    val body = resp.body.string()
                    val parsed = parseModelsDevJson(body)
                    if (parsed.isNotEmpty()) {
                        val payload = CachedCatalogPayload(System.currentTimeMillis(), parsed)
                        memoryCache = payload
                        if (cacheFile != null) {
                            runCatching {
                                cacheFile.parentFile?.mkdirs()
                                cacheFile.writeText(json.encodeToString(CachedCatalogPayload.serializer(), payload))
                            }
                        }
                        parsed
                    } else {
                        cached
                    }
                }
            }.getOrDefault(cached)
        }

    fun resolveContextWindow(modelId: String, cacheFile: File? = null): Int? {
        val norm = modelId.trim().lowercase()
        val cached = loadCached(cacheFile)
        for (p in cached) {
            val match = p.models.firstOrNull {
                it.id.lowercase() == norm || "${p.id}/${it.id}".lowercase() == norm
            }
            if (match != null && match.contextWindow > 0) return match.contextWindow
        }
        return lookupBuiltinContextWindow(modelId)
    }

    fun parseModelsDevJson(raw: String): List<CatalogProviderSpec> {
        val root = runCatching { json.parseToJsonElement(raw).jsonObject }.getOrNull() ?: return emptyList()
        val providers = mutableListOf<CatalogProviderSpec>()
        for ((providerId, elem) in root) {
            val obj = elem as? JsonObject ?: continue
            val name = obj["name"]?.jsonPrimitive?.contentOrNull?.takeIf { it.isNotBlank() } ?: providerId
            val apiUrl = obj["api"]?.jsonPrimitive?.contentOrNull?.trim().orEmpty()
            val npmPkg = obj["npm"]?.jsonPrimitive?.contentOrNull.orEmpty()
            val apiFormat = if (providerId == "anthropic" || npmPkg.contains("anthropic") || apiUrl.contains("anthropic.com")) {
                "anthropic"
            } else {
                "openai"
            }
            val modelsObj = obj["models"] as? JsonObject ?: continue
            val models = mutableListOf<CatalogModelSpec>()
            for ((modelKey, mElem) in modelsObj) {
                val m = mElem as? JsonObject ?: continue
                val limit = m["limit"] as? JsonObject
                val ctxWin = limit?.get("context")?.jsonPrimitive?.intOrNull ?: 128_000
                val maxOut = limit?.get("output")?.jsonPrimitive?.intOrNull ?: 16_384
                val modalities = m["modalities"] as? JsonObject
                val inputMods = modalities?.get("input") as? JsonArray
                val vision = inputMods?.any { it.jsonPrimitive.contentOrNull == "image" } == true
                models += CatalogModelSpec(
                    id = m["id"]?.jsonPrimitive?.contentOrNull?.takeIf { it.isNotBlank() } ?: modelKey,
                    name = m["name"]?.jsonPrimitive?.contentOrNull?.takeIf { it.isNotBlank() } ?: modelKey,
                    providerId = providerId,
                    contextWindow = ctxWin.coerceAtLeast(4_096),
                    maxOutput = maxOut.coerceAtLeast(1_024),
                    reasoning = m["reasoning"]?.jsonPrimitive?.booleanOrNull == true,
                    toolCall = m["tool_call"]?.jsonPrimitive?.booleanOrNull != false,
                    vision = vision,
                )
            }
            if (models.isNotEmpty()) {
                providers += CatalogProviderSpec(
                    id = providerId,
                    name = name,
                    apiUrl = apiUrl,
                    apiFormat = apiFormat,
                    models = models.sortedBy { it.name.lowercase() },
                )
            }
        }
        return providers.sortedBy { it.name.lowercase() }
    }
}
