package dev.codemap.explain.providers

import dev.codemap.explain.ANSWER_SCHEMA
import dev.codemap.explain.ExplanationException
import dev.codemap.explain.ExplanationProvider
import dev.codemap.explain.Tool
import kotlinx.serialization.SerializationException
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonPrimitive

/** `claude -p`, with a schema that it enforces itself. */
class ClaudeCodeProvider(private val environment: Map<String, String> = emptyMap()) : ExplanationProvider {
    override val id = "claude-code"
    override val name = "Claude Code"

    override fun find() = CommandLine.find("claude")

    override suspend fun check(tool: Tool) {
        if (CommandLine.run(tool, listOf("auth", "status"), "", environment).exitCode != 0) {
            throw ExplanationException("Claude Code is not signed in. Run `claude` in a terminal and sign in there.")
        }
    }

    override suspend fun ask(tool: Tool, prompt: String): String {
        val output = CommandLine.run(tool, ARGUMENTS, prompt, environment)
        val reply = try {
            Json.parseToJsonElement(output.text) as? JsonObject
        } catch (_: SerializationException) {
            null
        }
        val text = reply?.get("result")?.jsonPrimitive?.contentOrNull
        // `subtype` can say success for a failed request, so only these two count.
        val failed = output.exitCode != 0 || reply?.get("is_error")?.jsonPrimitive?.booleanOrNull == true
        if (failed) throw ExplanationException("Claude Code could not answer. ${text?.take(300) ?: output.reason()}")
        return (reply?.get("structured_output") as? JsonObject)?.toString() ?: text.orEmpty()
    }

    private companion object {
        val ARGUMENTS = listOf(
            "-p", "--output-format", "json", "--json-schema", ANSWER_SCHEMA,
            // No tools, no servers, and none of the hooks, skills or instructions set up on this machine.
            "--tools", "", "--strict-mcp-config", "--safe-mode",
            "--no-session-persistence",
        )
    }
}
