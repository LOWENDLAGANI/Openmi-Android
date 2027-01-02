package com.minetallest.openmi.data

import com.minetallest.openmi.agent.BuiltInToolSchemas
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.isActive
import kotlinx.coroutines.withContext
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonArray
import kotlinx.serialization.json.putJsonObject
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import java.io.BufferedReader
import java.io.InputStreamReader
import java.util.UUID
import java.util.concurrent.TimeUnit

@Serializable
data class LocalByokProvider(
    val id: String,
    val name: String,
    val baseUrl: String,
    val apiKey: String,
    val apiFormat: String = "openai", // "openai" | "anthropic"
    val models: List<String> = emptyList(),
    val modelContextWindows: Map<String, Int> = emptyMap(),
    val enabled: Boolean = true,
)

/**
 * Direct on-device streaming LLM client for local BYOK providers (OpenAI-compatible & Anthropic).
 * Sends requests directly from the phone to the user's configured provider endpoint with zero
 * Openmi Cloud middleman, queue, or policy restrictions.
 */
class DirectLlmClient(
    private val http: OkHttpClient = OkHttpClient.Builder()
        .connectTimeout(30, TimeUnit.SECONDS)
        .readTimeout(120, TimeUnit.SECONDS)
        .writeTimeout(60, TimeUnit.SECONDS)
        .build(),
) {
    private val json = Json {
        ignoreUnknownKeys = true
        encodeDefaults = true
    }
    private val jsonMedia = "application/json; charset=utf-8".toMediaType()

    suspend fun streamChat(
        provider: LocalByokProvider,
        model: String,
        messages: List<JsonObject>,
        reasoningEffort: String = "auto",
        allowedTools: List<String>? = null,
        extraTools: List<JsonObject> = emptyList(),
        temperature: Double? = null,
        onEvent: suspend (ChatStreamEvent) -> Unit,
    ) = withContext(Dispatchers.IO) {
        val tools = BuiltInToolSchemas.resolveSchemas(allowedTools, extraTools)
        val isAnthropic = provider.apiFormat.equals("anthropic", ignoreCase = true) ||
            provider.baseUrl.contains("anthropic.com", ignoreCase = true)
        if (isAnthropic) {
            streamAnthropic(provider, model, messages, tools, reasoningEffort, onEvent)
        } else {
            streamOpenAiCompatible(provider, model, messages, tools, reasoningEffort, temperature, onEvent)
        }
    }

    private suspend fun streamOpenAiCompatible(
        provider: LocalByokProvider,
        model: String,
        messages: List<JsonObject>,
        tools: List<JsonObject>,
        reasoningEffort: String,
        temperature: Double?,
        onEvent: suspend (ChatStreamEvent) -> Unit,
    ) {
        val endpoint = "${provider.baseUrl.trimEnd('/')}/chat/completions"
        val effort = normalizeReasoningEffort(reasoningEffort)
        val bodyObj = buildJsonObject {
            put("model", model)
            put("stream", true)
            putJsonObject("stream_options") { put("include_usage", true) }
            if (effort != "auto") put("reasoning_effort", effort)
            if (temperature != null && temperature.isFinite()) put("temperature", temperature)
            if (tools.isNotEmpty()) {
                putJsonArray("tools") { tools.forEach { add(it) } }
                put("parallel_tool_calls", true)
            }
            putJsonArray("messages") { messages.forEach { add(it) } }
        }

        val reqBuilder = Request.Builder()
            .url(endpoint)
            .header("Accept", "text/event-stream")
            .header("Content-Type", "application/json")
        if (provider.apiKey.isNotBlank()) {
            reqBuilder.header("Authorization", "Bearer ${provider.apiKey.trim()}")
        }
        val call = http.newCall(reqBuilder.post(bodyObj.toString().toRequestBody(jsonMedia)).build())
        val cancelHandle = currentCoroutineContext()[Job]?.invokeOnCompletion { cause ->
            if (cause != null) call.cancel()
        }

        try {
            call.execute().use { resp ->
                if (!resp.isSuccessful) {
                    val errText = resp.body.string().take(500)
                    onEvent(ChatStreamEvent.Error("http_${resp.code}", "Direct provider error (${resp.code}): $errText"))
                    return
                }

                data class PendingTool(var id: String = "", var name: String = "", val args: StringBuilder = StringBuilder())
                val pendingTools = linkedMapOf<Int, PendingTool>()
                var finishReason: String? = null
                var promptTokens: Int? = null
                var completionTokens: Int? = null

                BufferedReader(InputStreamReader(resp.body.byteStream(), Charsets.UTF_8)).use { reader ->
                    while (currentCoroutineContext().isActive) {
                        val line = reader.readLine() ?: break
                        if (!line.startsWith("data:")) continue
                        val data = line.removePrefix("data:").trim()
                        if (data.isEmpty() || data == "[DONE]") break
                        val chunk = runCatching { json.parseToJsonElement(data).jsonObject }.getOrNull() ?: continue

                        (chunk["usage"] as? JsonObject)?.let { u ->
                            u["prompt_tokens"]?.jsonPrimitive?.intOrNull?.let { promptTokens = it }
                            u["completion_tokens"]?.jsonPrimitive?.intOrNull?.let { completionTokens = it }
                        }

                        val choices = chunk["choices"] as? JsonArray ?: continue
                        val first = choices.firstOrNull() as? JsonObject ?: continue
                        first["finish_reason"]?.jsonPrimitive?.contentOrNull?.takeIf { it.isNotBlank() }?.let {
                            finishReason = it
                        }
                        val delta = first["delta"] as? JsonObject ?: continue

                        val reasoning = delta["reasoning_content"]?.jsonPrimitive?.contentOrNull
                            ?: delta["reasoning"]?.jsonPrimitive?.contentOrNull
                        if (!reasoning.isNullOrEmpty()) {
                            onEvent(ChatStreamEvent.ThinkingDelta(reasoning))
                        }
                        val content = delta["content"]?.jsonPrimitive?.contentOrNull
                        if (!content.isNullOrEmpty()) {
                            onEvent(ChatStreamEvent.TextDelta(content))
                        }

                        val tcArr = delta["tool_calls"] as? JsonArray
                        if (tcArr != null) {
                            for (tcEl in tcArr) {
                                val tc = tcEl as? JsonObject ?: continue
                                val idx = tc["index"]?.jsonPrimitive?.intOrNull ?: pendingTools.size
                                val acc = pendingTools.getOrPut(idx) { PendingTool() }
                                tc["id"]?.jsonPrimitive?.contentOrNull?.takeIf { it.isNotBlank() }?.let { acc.id = it }
                                val fn = tc["function"] as? JsonObject
                                fn?.get("name")?.jsonPrimitive?.contentOrNull?.takeIf { it.isNotBlank() }?.let {
                                    acc.name += it
                                }
                                fn?.get("arguments")?.jsonPrimitive?.contentOrNull?.let { acc.args.append(it) }
                            }
                        }
                    }
                }

                for ((_, acc) in pendingTools) {
                    if (acc.name.isBlank()) continue
                    val callId = acc.id.ifBlank { "call_${UUID.randomUUID().toString().take(10)}" }
                    val parsedArgs = runCatching {
                        val raw = acc.args.toString().trim()
                        if (raw.isEmpty()) JsonObject(emptyMap()) else json.parseToJsonElement(raw).jsonObject
                    }.getOrElse { JsonObject(emptyMap()) }
                    onEvent(ChatStreamEvent.ToolCall(callId = callId, toolName = acc.name.trim(), arguments = parsedArgs))
                }

                onEvent(
                    ChatStreamEvent.Done(
                        finishReason = finishReason ?: if (pendingTools.isNotEmpty()) "tool_calls" else "stop",
                        promptTokens = promptTokens,
                        completionTokens = completionTokens,
                    ),
                )
            }
        } catch (e: Exception) {
            if (currentCoroutineContext().isActive) {
                onEvent(ChatStreamEvent.Error("network_error", e.message ?: e.javaClass.simpleName))
            }
        } finally {
            cancelHandle?.dispose()
        }
    }

    private suspend fun streamAnthropic(
        provider: LocalByokProvider,
        model: String,
        messages: List<JsonObject>,
        tools: List<JsonObject>,
        reasoningEffort: String,
        onEvent: suspend (ChatStreamEvent) -> Unit,
    ) {
        val endpoint = "${provider.baseUrl.trimEnd('/')}/messages"
        val systemText = messages.filter { it["role"]?.jsonPrimitive?.contentOrNull == "system" }
            .mapNotNull { it["content"]?.jsonPrimitive?.contentOrNull }
            .joinToString("\n\n")

        val anthropicMsgs = buildAnthropicMessages(messages)
        val anthropicTools = tools.mapNotNull { t ->
            val fn = t["function"] as? JsonObject ?: return@mapNotNull null
            buildJsonObject {
                put("name", fn["name"]?.jsonPrimitive?.contentOrNull.orEmpty())
                put("description", fn["description"]?.jsonPrimitive?.contentOrNull.orEmpty())
                put("input_schema", fn["parameters"] ?: buildJsonObject { put("type", "object") })
            }
        }
        val maxOut = ModelsDevCatalog.lookupBuiltinMaxOutput(model)?.coerceAtMost(32_768) ?: 16_384
        val effort = normalizeReasoningEffort(reasoningEffort)
        val thinkingBudget = when (effort) {
            "low" -> 2048
            "medium" -> 6144
            "high" -> 16384
            else -> null
        }
        val effectiveMaxTokens = if (thinkingBudget != null) maxOf(maxOut, thinkingBudget + 8192) else maxOut

        val bodyObj = buildJsonObject {
            put("model", model)
            put("max_tokens", effectiveMaxTokens)
            put("stream", true)
            if (systemText.isNotBlank()) put("system", systemText)
            if (thinkingBudget != null) {
                putJsonObject("thinking") {
                    put("type", "enabled")
                    put("budget_tokens", thinkingBudget)
                }
            }
            if (anthropicTools.isNotEmpty()) {
                putJsonArray("tools") { anthropicTools.forEach { add(it) } }
            }
            putJsonArray("messages") { anthropicMsgs.forEach { add(it) } }
        }

        val req = Request.Builder()
            .url(endpoint)
            .header("Accept", "text/event-stream")
            .header("Content-Type", "application/json")
            .header("x-api-key", provider.apiKey.trim())
            .header("anthropic-version", "2023-06-01")
            .post(bodyObj.toString().toRequestBody(jsonMedia))
            .build()

        val call = http.newCall(req)
        val cancelHandle = currentCoroutineContext()[Job]?.invokeOnCompletion { cause ->
            if (cause != null) call.cancel()
        }

        try {
            call.execute().use { resp ->
                if (!resp.isSuccessful) {
                    val errText = resp.body.string().take(500)
                    onEvent(ChatStreamEvent.Error("http_${resp.code}", "Anthropic error (${resp.code}): $errText"))
                    return
                }

                data class BlockAcc(val type: String, val id: String, val name: String, val args: StringBuilder = StringBuilder())
                val blocks = linkedMapOf<Int, BlockAcc>()
                var finishReason: String? = null
                var promptTokens: Int? = null
                var completionTokens: Int? = null

                BufferedReader(InputStreamReader(resp.body.byteStream(), Charsets.UTF_8)).use { reader ->
                    while (currentCoroutineContext().isActive) {
                        val line = reader.readLine() ?: break
                        if (!line.startsWith("data:")) continue
                        val data = line.removePrefix("data:").trim()
                        if (data.isEmpty()) continue
                        val ev = runCatching { json.parseToJsonElement(data).jsonObject }.getOrNull() ?: continue
                        when (ev["type"]?.jsonPrimitive?.contentOrNull) {
                            "message_start" -> {
                                val usage = (ev["message"] as? JsonObject)?.get("usage") as? JsonObject
                                usage?.get("input_tokens")?.jsonPrimitive?.intOrNull?.let { promptTokens = it }
                            }
                            "content_block_start" -> {
                                val idx = ev["index"]?.jsonPrimitive?.intOrNull ?: continue
                                val cb = ev["content_block"] as? JsonObject ?: continue
                                val cbType = cb["type"]?.jsonPrimitive?.contentOrNull.orEmpty()
                                if (cbType == "tool_use") {
                                    blocks[idx] = BlockAcc(
                                        type = cbType,
                                        id = cb["id"]?.jsonPrimitive?.contentOrNull.orEmpty(),
                                        name = cb["name"]?.jsonPrimitive?.contentOrNull.orEmpty(),
                                    )
                                }
                            }
                            "content_block_delta" -> {
                                val idx = ev["index"]?.jsonPrimitive?.intOrNull ?: -1
                                val delta = ev["delta"] as? JsonObject ?: continue
                                when (delta["type"]?.jsonPrimitive?.contentOrNull) {
                                    "text_delta" -> delta["text"]?.jsonPrimitive?.contentOrNull?.let {
                                        if (it.isNotEmpty()) onEvent(ChatStreamEvent.TextDelta(it))
                                    }
                                    "thinking_delta" -> delta["thinking"]?.jsonPrimitive?.contentOrNull?.let {
                                        if (it.isNotEmpty()) onEvent(ChatStreamEvent.ThinkingDelta(it))
                                    }
                                    "input_json_delta" -> delta["partial_json"]?.jsonPrimitive?.contentOrNull?.let {
                                        blocks[idx]?.args?.append(it)
                                    }
                                }
                            }
                            "message_delta" -> {
                                val delta = ev["delta"] as? JsonObject
                                delta?.get("stop_reason")?.jsonPrimitive?.contentOrNull?.let { finishReason = it }
                                val usage = ev["usage"] as? JsonObject
                                usage?.get("output_tokens")?.jsonPrimitive?.intOrNull?.let { completionTokens = it }
                            }
                        }
                    }
                }

                for ((_, blk) in blocks) {
                    if (blk.type != "tool_use" || blk.name.isBlank()) continue
                    val parsedArgs = runCatching {
                        val raw = blk.args.toString().trim()
                        if (raw.isEmpty()) JsonObject(emptyMap()) else json.parseToJsonElement(raw).jsonObject
                    }.getOrElse { JsonObject(emptyMap()) }
                    onEvent(
                        ChatStreamEvent.ToolCall(
                            callId = blk.id.ifBlank { "call_${UUID.randomUUID().toString().take(10)}" },
                            toolName = blk.name,
                            arguments = parsedArgs,
                        ),
                    )
                }

                onEvent(
                    ChatStreamEvent.Done(
                        finishReason = finishReason ?: if (blocks.isNotEmpty()) "tool_use" else "end_turn",
                        promptTokens = promptTokens,
                        completionTokens = completionTokens,
                    ),
                )
            }
        } catch (e: Exception) {
            if (currentCoroutineContext().isActive) {
                onEvent(ChatStreamEvent.Error("network_error", e.message ?: e.javaClass.simpleName))
            }
        } finally {
            cancelHandle?.dispose()
        }
    }

    private fun buildAnthropicMessages(messages: List<JsonObject>): List<JsonObject> {
        val out = mutableListOf<JsonObject>()
        val pendingUserBlocks = mutableListOf<JsonObject>()

        fun flushUserBlocks() {
            if (pendingUserBlocks.isEmpty()) return
            out += buildJsonObject {
                put("role", "user")
                put("content", JsonArray(pendingUserBlocks.toList()))
            }
            pendingUserBlocks.clear()
        }

        for (m in messages) {
            val role = m["role"]?.jsonPrimitive?.contentOrNull ?: continue
            if (role == "system") continue
            when (role) {
                "tool" -> {
                    pendingUserBlocks += buildJsonObject {
                        put("type", "tool_result")
                        put("tool_use_id", m["tool_call_id"]?.jsonPrimitive?.contentOrNull ?: "tool_0")
                        put("content", m["content"]?.jsonPrimitive?.contentOrNull.orEmpty())
                    }
                }
                "user" -> {
                    val contentEl = m["content"]
                    if (contentEl is JsonPrimitive) {
                        pendingUserBlocks += buildJsonObject {
                            put("type", "text")
                            put("text", contentEl.contentOrNull.orEmpty())
                        }
                    } else if (contentEl is JsonArray) {
                        for (part in contentEl) {
                            val obj = part as? JsonObject ?: continue
                            if (obj["type"]?.jsonPrimitive?.contentOrNull == "text") {
                                pendingUserBlocks += buildJsonObject {
                                    put("type", "text")
                                    put("text", obj["text"]?.jsonPrimitive?.contentOrNull.orEmpty())
                                }
                            }
                        }
                    }
                }
                "assistant" -> {
                    flushUserBlocks()
                    val blocks = mutableListOf<JsonObject>()
                    val text = m["content"]?.jsonPrimitive?.contentOrNull.orEmpty()
                    if (text.isNotEmpty()) {
                        blocks += buildJsonObject {
                            put("type", "text")
                            put("text", text)
                        }
                    }
                    val tcs = m["tool_calls"] as? JsonArray
                    if (tcs != null) {
                        for (tcEl in tcs) {
                            val tc = tcEl as? JsonObject ?: continue
                            val fn = tc["function"] as? JsonObject ?: continue
                            val rawArgs = fn["arguments"]?.jsonPrimitive?.contentOrNull.orEmpty()
                            val parsedInput = runCatching {
                                if (rawArgs.isBlank()) JsonObject(emptyMap()) else json.parseToJsonElement(rawArgs).jsonObject
                            }.getOrElse { JsonObject(emptyMap()) }
                            blocks += buildJsonObject {
                                put("type", "tool_use")
                                put("id", tc["id"]?.jsonPrimitive?.contentOrNull ?: "tool_0")
                                put("name", fn["name"]?.jsonPrimitive?.contentOrNull.orEmpty())
                                put("input", parsedInput)
                            }
                        }
                    }
                    if (blocks.isNotEmpty()) {
                        out += buildJsonObject {
                            put("role", "assistant")
                            put("content", JsonArray(blocks))
                        }
                    }
                }
            }
        }
        flushUserBlocks()
        if (out.isNotEmpty() && out.first()["role"]?.jsonPrimitive?.contentOrNull != "user") {
            out.add(
                0,
                buildJsonObject {
                    put("role", "user")
                    put("content", buildJsonArray {
                        add(buildJsonObject {
                            put("type", "text")
                            put("text", "Continue the task.")
                        })
                    })
                },
            )
        }
        return out
    }
}
