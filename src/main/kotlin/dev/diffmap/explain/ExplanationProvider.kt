package dev.diffmap.explain

/**
 * One AI command-line tool. Everything that is special about a tool stays inside its provider, so the map, prompts,
 * checks and cache never know which one is in use. A request is cancelled by cancelling the coroutine.
 */
interface ExplanationProvider {
    val id: String
    val name: String

    /** The shape of the tool's logo, as SVG path data in a box of 24 by 24. It stands for the [name] where there is little room. */
    val logo: String? get() = null

    /** Whether the developer has to write the arguments. */
    val takesArguments: Boolean get() = false

    /** Looks for the installed program without running it. */
    fun find(): String?

    /** Throws when the tool cannot be used, for example because nobody is signed in. Sends no code. */
    suspend fun check(tool: Tool)

    /** Sends one prompt and returns the text of the reply. A tool that can hold its reply to a JSON [schema] uses it. */
    suspend fun ask(tool: Tool, prompt: String, schema: String): String
}

data class Tool(val path: String, val arguments: List<String> = emptyList())

class Connection(val provider: ExplanationProvider, val tool: Tool) {
    /** Who gets the code. Consent is for exactly this, so another program or argument needs its own. */
    val recipient get() = (listOf(provider.id, tool.path) + tool.arguments).joinToString("\u001f")
}

/** The message is written for the developer. */
class ExplanationException(message: String) : Exception(message)
