package com.minetallest.openmi

import com.minetallest.openmi.agent.BuiltInToolSchemas
import com.minetallest.openmi.agent.ChatCompactionAndExport
import com.minetallest.openmi.agent.OpenmiToolExecutor
import com.minetallest.openmi.agent.SafetyDecision
import com.minetallest.openmi.agent.SafetyMode
import com.minetallest.openmi.agent.SafetyPolicy
import com.minetallest.openmi.agent.SwarmSpec
import com.minetallest.openmi.data.ModelsDevCatalog
import com.minetallest.openmi.termux.RollingShellBuffer
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class AuditFixesTest {

    @Test
    fun modelsDevCatalogParsesProvidersAndResolvesContextWindows() {
        val sampleJson = """
            {
              "openai": {
                "name": "OpenAI",
                "api": "https://api.openai.com/v1",
                "models": {
                  "gpt-5": {
                    "id": "gpt-5",
                    "name": "GPT-5",
                    "reasoning": true,
                    "tool_call": true,
                    "modalities": { "input": ["text", "image"] },
                    "limit": { "context": 400000, "output": 128000 }
                  }
                }
              },
              "anthropic": {
                "name": "Anthropic",
                "api": "https://api.anthropic.com/v1",
                "models": {
                  "claude-sonnet-4-20250514": {
                    "id": "claude-sonnet-4-20250514",
                    "name": "Claude Sonnet 4",
                    "limit": { "context": 200000, "output": 64000 }
                  }
                }
              }
            }
        """.trimIndent()
        val providers = ModelsDevCatalog.parseModelsDevJson(sampleJson)
        assertEquals(2, providers.size)
        val anthropic = providers.first { it.id == "anthropic" }
        assertEquals("anthropic", anthropic.apiFormat)
        assertEquals(200_000, anthropic.models.first().contextWindow)
        val openai = providers.first { it.id == "openai" }
        assertEquals("openai", openai.apiFormat)
        assertTrue(openai.models.first().vision)
        assertEquals(400_000, openai.models.first().contextWindow)
        assertEquals(1_048_576, ModelsDevCatalog.lookupBuiltinContextWindow("gemini-2.5-pro"))
        assertEquals(200_000, ModelsDevCatalog.lookupBuiltinContextWindow("claude-sonnet-4-20250514"))
    }

    @Test
    fun builtInToolSchemasProvideCompleteLocalToolCatalog() {
        val allNames = BuiltInToolSchemas.resolveSchemas(allowedTools = null, extraTools = emptyList())
            .mapNotNull { it["function"]?.jsonObject?.get("name")?.jsonPrimitive?.content }
            .toSet()
        assertTrue("run_command" in allNames)
        assertTrue("read_task_output" in allNames)
        assertTrue("stop_task" in allNames)
        assertTrue("list_tasks" in allNames)
        assertTrue("read_file" in allNames)
        assertTrue("write_file" in allNames)
        assertTrue("edit_file" in allNames)
        assertTrue("grep" in allNames)
        assertTrue("glob" in allNames)
        assertTrue("spawn_agent" in allNames)
        assertTrue("ask_user" in allNames)

        val subset = BuiltInToolSchemas.resolveSchemas(allowedTools = listOf("read_file", "grep"), extraTools = emptyList())
        assertEquals(2, subset.size)
    }

    @Test
    fun rollingShellBufferPreservesHeadAndLiveTailOnLargeLogs() {
        val buf = RollingShellBuffer(headLimit = 64, tailLimit = 128)
        buf.append("HEADER_START_" + "a".repeat(100))
        buf.append("m".repeat(500))
        buf.append("FINAL_ERROR_LINE_42")
        val rendered = buf.toString()
        assertTrue(rendered.startsWith("HEADER_START_"))
        assertTrue(rendered.endsWith("FINAL_ERROR_LINE_42"))
        assertTrue(rendered.contains("middle characters omitted"))
    }

    @Test
    fun codeAwareTokenEstimatorAndAdaptiveTailScaleProperly() {
        val prose = "hello world ".repeat(200)
        val code = "fun f(a: Int): Map<String, List<Int>> { return mapOf(\"k\" to listOf(1, 2, 3)); }\n".repeat(30)
        val proseDensity = prose.length.toDouble() / ChatCompactionAndExport.estimateTextTokens(prose)
        val codeDensity = code.length.toDouble() / ChatCompactionAndExport.estimateTextTokens(code)
        assertTrue("Code should consume more tokens per char than prose", codeDensity < proseDensity)

        val smallTail = ChatCompactionAndExport.recentTailCharsForLimit(32_000)
        val largeTail = ChatCompactionAndExport.recentTailCharsForLimit(400_000)
        assertTrue(smallTail < largeTail)
    }

    @Test
    fun planModeBlocksBrowserAndMutationsWhileAllowingReadOnlyTools() {
        assertFalse("browser" in SafetyPolicy.PLAN_MODE_ALLOWED_TOOLS)
        assertTrue("read_file" in SafetyPolicy.PLAN_MODE_ALLOWED_TOOLS)
        assertTrue("grep" in SafetyPolicy.PLAN_MODE_ALLOWED_TOOLS)
        val writeDecision = SafetyPolicy.evaluate(
            mode = SafetyMode.FULL_ACCESS,
            planMode = true,
            toolName = "write_file",
            args = buildJsonObject { put("path", "a.kt") },
            rules = com.minetallest.openmi.agent.ProjectPermissionRules(),
        )
        assertTrue(writeDecision is SafetyDecision.Deny)
        val browserDecision = SafetyPolicy.evaluate(
            mode = SafetyMode.FULL_ACCESS,
            planMode = true,
            toolName = "browser",
            args = buildJsonObject { put("action", "open") },
            rules = com.minetallest.openmi.agent.ProjectPermissionRules(),
        )
        assertTrue(browserDecision is SafetyDecision.Deny)
    }

    @Test
    fun swarmEffectiveParallelismAndSmartEditPass3ReplaceAll() {
        val workers = SwarmSpec.effectiveMaxParallelWorkers()
        assertTrue(workers in 2..6)

        val content = "val x = 1   \nval y = 2\nval x = 1\t\nval y = 2\n"
        val ambiguous = OpenmiToolExecutor.applySmartEdit(content, "val x = 1\nval y = 2", "val x = 9\nval y = 2", replaceAll = false)
        assertNull(ambiguous.updated)
        assertNotNull(ambiguous.error)

        val replaced = OpenmiToolExecutor.applySmartEdit(content, "val x = 1\nval y = 2", "val x = 9\nval y = 2", replaceAll = true)
        assertEquals(2, replaced.replacements)
        assertEquals("whitespace-tolerant replace-all", replaced.mode)
        assertEquals("val x = 9\nval y = 2\nval x = 9\nval y = 2\n", replaced.updated)
    }
}
