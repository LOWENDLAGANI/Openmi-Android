package com.minetallest.openmi.agent

import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.add
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonArray
import kotlinx.serialization.json.putJsonObject

/**
 * Complete local OpenAI-format JSON schemas for Openmi Android's built-in tools.
 * Allows direct local BYOK execution against any provider without depending on
 * Openmi Cloud's `/functions/v1/chat` to inject tool definitions.
 */
object BuiltInToolSchemas {

    private fun fn(
        name: String,
        description: String,
        required: List<String> = emptyList(),
        props: kotlinx.serialization.json.JsonObjectBuilder.() -> Unit,
    ): JsonObject = buildJsonObject {
        put("type", "function")
        putJsonObject("function") {
            put("name", name)
            put("description", description)
            putJsonObject("parameters") {
                put("type", "object")
                putJsonObject("properties", props)
                if (required.isNotEmpty()) {
                    putJsonArray("required") { required.forEach { add(it) } }
                }
            }
        }
    }

    private fun prop(type: String, description: String): JsonObject = buildJsonObject {
        put("type", type)
        put("description", description)
    }

    val ALL_SCHEMAS: Map<String, JsonObject> = linkedMapOf(
        "read_file" to fn(
            name = "read_file",
            description = "Read a file with line numbers (default 1000 lines, max 2000 lines / 50 KB per page).",
            required = listOf("path"),
        ) {
            put("path", prop("string", "Relative or allowed path to the file"))
            put("offset", prop("integer", "1-based start line (default 1)"))
            put("limit", prop("integer", "Max lines to read (1-2000, default 1000)"))
        },
        "write_file" to fn(
            name = "write_file",
            description = "Create or overwrite a file in the workspace (supports optional append=true).",
            required = listOf("path", "content"),
        ) {
            put("path", prop("string", "Path to the file"))
            put("content", prop("string", "Content to write"))
            put("append", prop("boolean", "When true, append to the end of the file instead of overwriting"))
        },
        "edit_file" to fn(
            name = "edit_file",
            description = "Replace a unique occurrence of old_string with new_string (rejects ambiguous matches unless replace_all=true).",
            required = listOf("path", "old_string", "new_string"),
        ) {
            put("path", prop("string", "Path to the file"))
            put("old_string", prop("string", "Exact existing text to replace"))
            put("new_string", prop("string", "Replacement text"))
            put("replace_all", prop("boolean", "Replace all occurrences instead of requiring a unique match"))
        },
        "delete_file" to fn(
            name = "delete_file",
            description = "Delete a file or directory inside the workspace.",
            required = listOf("path"),
        ) {
            put("path", prop("string", "Path to delete"))
        },
        "move_file" to fn(
            name = "move_file",
            description = "Move or rename a file or directory inside the workspace.",
            required = listOf("from", "to"),
        ) {
            put("from", prop("string", "Source path"))
            put("to", prop("string", "Destination path"))
        },
        "list_dir" to fn(
            name = "list_dir",
            description = "List entries in a directory.",
        ) {
            put("path", prop("string", "Directory path (default '.')"))
        },
        "grep" to fn(
            name = "grep",
            description = "Search files using regex or fixed string (uses ripgrep when installed).",
            required = listOf("pattern"),
        ) {
            put("pattern", prop("string", "Search regex or literal pattern"))
            put("path", prop("string", "Directory or file to search (default '.')"))
            put("include", prop("string", "Optional glob filter (e.g. '*.kt')"))
            put("ignore_case", prop("boolean", "Case-insensitive search"))
            put("max_results", prop("integer", "Max matches to return (1-300, default 100)"))
            put("context_lines", prop("integer", "Context lines around each match (0-5)"))
        },
        "glob" to fn(
            name = "glob",
            description = "Find files matching a glob pattern (e.g. '**/*.kt', 'src/**/*.ts').",
            required = listOf("pattern"),
        ) {
            put("pattern", prop("string", "Glob pattern"))
            put("path", prop("string", "Base directory (default '.')"))
            put("max_results", prop("integer", "Max files to return (1-300, default 150)"))
        },
        "run_command" to fn(
            name = "run_command",
            description = "Execute a shell command (persists cwd and exported env vars across calls). Exceeding foreground timeout auto-backgrounds and returns task_id.",
            required = listOf("command"),
        ) {
            put("command", prop("string", "Shell command to run"))
            put("timeout_ms", prop("integer", "Foreground timeout in ms (2000-600000, default 60000)"))
            put("run_in_background", prop("boolean", "Run immediately in background and return task_id"))
        },
        "read_task_output" to fn(
            name = "read_task_output",
            description = "Read status and output of a background command task.",
            required = listOf("task_id"),
        ) {
            put("task_id", prop("string", "Background task_id"))
            put("offset", prop("integer", "Optional character offset for incremental log reads"))
            put("tail_lines", prop("integer", "Optional trailing line count"))
        },
        "stop_task" to fn(
            name = "stop_task",
            description = "Terminate a running background task.",
            required = listOf("task_id"),
        ) {
            put("task_id", prop("string", "Background task_id"))
        },
        "list_tasks" to fn(
            name = "list_tasks",
            description = "List active and recent background tasks.",
        ) {},
        "todo_write" to fn(
            name = "todo_write",
            description = "Create or update the persistent task checklist.",
            required = listOf("todos"),
        ) {
            putJsonObject("todos") {
                put("type", "array")
                put("description", "Checklist items")
                putJsonObject("items") {
                    put("type", "object")
                    putJsonObject("properties") {
                        put("id", prop("string", "Item ID"))
                        put("content", prop("string", "Task description"))
                        put("status", prop("string", "pending | in_progress | completed"))
                    }
                }
            }
        },
        "memory_write" to fn(
            name = "memory_write",
            description = "Persist a note in project memory.",
            required = listOf("content"),
        ) {
            put("content", prop("string", "Markdown note to store"))
            put("mode", prop("string", "append or replace"))
        },
        "web_search" to fn(
            name = "web_search",
            description = "Search the web (works locally via DuckDuckGo even without Openmi Cloud).",
            required = listOf("query"),
        ) {
            put("query", prop("string", "Search query"))
            put("max_results", prop("integer", "Max results (1-10, default 6)"))
        },
        "web_fetch" to fn(
            name = "web_fetch",
            description = "Fetch text content from an HTTP/HTTPS URL.",
            required = listOf("url"),
        ) {
            put("url", prop("string", "URL to fetch"))
            put("max_chars", prop("integer", "Max characters (500-32768)"))
        },
        "ask_user" to fn(
            name = "ask_user",
            description = "Ask the user a clarifying question with optional choices.",
            required = listOf("question"),
        ) {
            put("question", prop("string", "Question to ask the user"))
            putJsonObject("options") {
                put("type", "array")
                putJsonObject("items") { put("type", "string") }
                put("description", "Optional choices")
            }
            put("allow_custom", prop("boolean", "Allow custom text reply"))
        },
        "spawn_agent" to fn(
            name = "spawn_agent",
            description = "Spawn a focused sub-agent (`explore`, `researcher`, `worker`, or a custom project agent).",
            required = listOf("prompt"),
        ) {
            put("prompt", prop("string", "Task instructions for the sub-agent"))
            put("subagent_type", prop("string", "explore | researcher | worker | custom agent name"))
            put("context", prop("string", "Optional context from parent agent"))
        },
    )

    fun resolveSchemas(allowedTools: List<String>?, extraTools: List<JsonObject>): List<JsonObject> {
        val base = if (allowedTools == null) {
            ALL_SCHEMAS.values.toList()
        } else {
            val allowedSet = allowedTools.map { SwarmSpec.canonicalToolName(it) }.toSet()
            ALL_SCHEMAS.filterKeys { it in allowedSet }.values.toList()
        }
        val existingNames = base.mapNotNull {
            (it["function"] as? JsonObject)?.get("name")?.let { n ->
                (n as? kotlinx.serialization.json.JsonPrimitive)?.content
            }
        }.toSet()
        val extras = extraTools.filter { tool ->
            val name = (tool["function"] as? JsonObject)?.get("name")?.let { n ->
                (n as? kotlinx.serialization.json.JsonPrimitive)?.content
            }
            name == null || name !in existingNames
        }
        return base + extras
    }
}
