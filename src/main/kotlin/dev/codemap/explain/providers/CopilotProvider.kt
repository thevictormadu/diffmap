package dev.codemap.explain.providers

import dev.codemap.explain.ExplanationException
import dev.codemap.explain.ExplanationProvider
import dev.codemap.explain.Tool

/** GitHub Copilot CLI. It ignores piped text when `-p` is given, so the prompt is only piped. */
class CopilotProvider(private val environment: Map<String, String> = emptyMap()) : ExplanationProvider {
    override val id = "copilot"
    override val name = "GitHub Copilot"

    override fun find() = CommandLine.find("copilot")

    /** It has no way to ask whether somebody is signed in. The first request tells. */
    override suspend fun check(tool: Tool) {
        val output = CommandLine.run(tool, listOf("--version"), "", environment)
        if (output.exitCode != 0) throw ExplanationException("Copilot CLI does not work. ${output.reason()}")
    }

    override suspend fun ask(tool: Tool, prompt: String, schema: String): String {
        // A developer may have allowed everything for their own use. That must not count here.
        val output = CommandLine.run(tool, ARGUMENTS, prompt, mapOf("COPILOT_ALLOW_ALL" to "false") + environment)
        if (output.exitCode != 0) {
            throw ExplanationException("Copilot could not answer. ${output.reason()} If you are not signed in, run `copilot login` in a terminal.")
        }
        return output.text
    }

    private companion object {
        val ARGUMENTS = listOf(
            "-s", "--no-ask-user", "--no-color", "--no-auto-update",
            // Only a tool called "none" is available, and there is none. Tried with version 1.0.125: an empty value
            // is not documented, and denials are a second guard. Check this again when the version changes.
            "--available-tools=none", "--deny-tool=shell", "--deny-tool=write", "--deny-tool=read",
            "--disable-builtin-mcps", "--no-custom-instructions", "--sync-session=off",
        )
    }
}
