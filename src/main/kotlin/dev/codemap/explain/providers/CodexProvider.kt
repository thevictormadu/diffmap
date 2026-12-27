package dev.codemap.explain.providers

import dev.codemap.explain.ExplanationException
import dev.codemap.explain.ExplanationProvider
import dev.codemap.explain.Tool

/** `codex exec`, which prints only the answer to stdout. */
class CodexProvider(private val environment: Map<String, String> = emptyMap()) : ExplanationProvider {
    override val id = "codex"
    override val name = "Codex"

    override fun find() = CommandLine.find("codex")

    override suspend fun check(tool: Tool) {
        if (CommandLine.run(tool, listOf("login", "status"), "", environment).exitCode != 0) {
            throw ExplanationException("Codex is not signed in. Run `codex login` in a terminal.")
        }
    }

    override suspend fun ask(tool: Tool, prompt: String, schema: String): String {
        val output = CommandLine.run(tool, ARGUMENTS, prompt, environment)
        if (output.exitCode != 0) throw ExplanationException("Codex could not answer. ${reason(output)}")
        return output.text
    }

    /** It repeats the whole prompt before the error, and code does not belong in a message. */
    private fun reason(output: Output) =
        output.errors.lines().lastOrNull { it.startsWith("error:", ignoreCase = true) }?.substringAfter(":")?.trim()?.take(300)
            ?: "It stopped with code ${output.exitCode}."

    private companion object {
        /**
         * Its read-only sandbox still lets it read any file on the machine, so what can read is switched off by name.
         * Tried with version 0.177.4: it could not read a file outside its folder, write one or search the web.
         * Check this again when the version changes, because a new version may add a tool or rename one.
         */
        val OFF = listOf(
            "shell_tool", "unified_exec", "code_mode_host", "shell_snapshot", "view_image", "apps", "plugins", "remote_plugin", "hooks",
            "browser_use", "browser_use_external", "browser_use_full_cdp_access", "in_app_browser", "computer_use", "multi_agent", "image_generation",
        )
        val ARGUMENTS = listOf(
            "exec", "--skip-git-repo-check", "--ephemeral", "--ignore-user-config", "--ignore-rules", "--sandbox", "read-only", "--color", "never",
        ) + OFF.flatMap { listOf("--disable", it) } + listOf(
            "-c", "web_search=\"disabled\"", "-c", "approval_policy=\"never\"", "-c", "project_doc_max_bytes=0", "-",
        )
    }
}
