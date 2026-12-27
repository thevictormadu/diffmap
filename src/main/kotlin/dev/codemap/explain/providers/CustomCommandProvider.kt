package dev.codemap.explain.providers

import dev.codemap.explain.ExplanationException
import dev.codemap.explain.ExplanationProvider
import dev.codemap.explain.Tool
import java.io.File

/** Any other tool: the prompt goes in through stdin and the JSON comes out through stdout. */
class CustomCommandProvider(private val environment: Map<String, String> = emptyMap()) : ExplanationProvider {
    override val id = "custom"
    override val name = "Custom command"
    override val takesArguments = true

    override fun find(): String? = null

    override suspend fun check(tool: Tool) {
        if (!File(tool.path).canExecute()) throw ExplanationException("${tool.path.ifEmpty { "No program" }} cannot be run. Check the path.")
    }

    override suspend fun ask(tool: Tool, prompt: String, schema: String): String {
        val output = CommandLine.run(tool, tool.arguments, prompt, environment)
        if (output.exitCode != 0) throw ExplanationException("The command failed. ${output.reason()}")
        return output.text
    }
}
