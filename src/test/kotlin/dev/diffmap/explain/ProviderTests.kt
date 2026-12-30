package dev.diffmap.explain

import dev.diffmap.explain.providers.ClaudeCodeProvider
import dev.diffmap.explain.providers.CodexProvider
import dev.diffmap.explain.providers.CopilotProvider
import dev.diffmap.explain.providers.CustomCommandProvider
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.int
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

/** Answers from memory, so the map, prompts, checks and cache can be tested without any program. */
class FakeProvider(private val mode: String, private val prompts: MutableList<String>) : ExplanationProvider {
    override val id = "fake"
    override val name = "Fake"
    var running = false

    override fun find(): String? = null
    override suspend fun check(tool: Tool) = Unit
    override suspend fun ask(tool: Tool, prompt: String, schema: String): String {
        prompts += prompt
        if (mode == "slow") {
            running = true
            try { CompletableDeferred<Unit>().await() } finally { running = false }
        }
        if (mode == "fails") throw ExplanationException("The service is not available")
        if (mode == "broken" || (mode == "broken-once" && prompts.size == 1)) return "Sorry"
        if ("\n### Change to summarise\n" in prompt) {
            val changed = Regex("^id: (.+)$", RegexOption.MULTILINE).findAll(prompt).map { it.groupValues[1] }.toList()
            val made = if (mode == "invented") """,{"text":"Not real.","ids":["shop.Made#up()"]}""" else ""
            return """{"overview":"Changes ${changed.size} things.","items":[{"text":"Does it.","ids":[${changed.joinToString(",") { "\"$it\"" }}]}$made]}"""
        }
        if ("\n### Task\n" in prompt) {
            val task = prompt.substringAfter("\n### Task\n").substringBefore("\n")
            val changed = Regex("^id: (.+)$", RegexOption.MULTILINE).findAll(prompt).map { it.groupValues[1] } + if (mode == "invented") sequenceOf("shop.Made#up()") else emptySequence()
            return changed.joinToString(",", "{\"askedNotFound\":[{\"quote\":\"$task\",\"question\":\"Is this done?\"}],\"foundNotAsked\":[", "]}") { "{\"id\":\"$it\",\"question\":\"Why $it?\"}" }
        }
        val ids = Regex("^### (?:Method|Connection|Flow): (.+)$", RegexOption.MULTILINE).findAll(prompt).map { it.groupValues[1] } +
            if (mode == "invented") sequenceOf("shop.Made#up()") else emptySequence()
        return ids.joinToString(",", "{\"explanations\":[", "]}") { "{\"id\":\"$it\",\"summary\":\"Explains $it.\",\"warning\":null}" }
    }
}

class FakeProviderTest : ProviderContract() {
    private val prompts = mutableListOf<String>()
    private lateinit var fake: FakeProvider
    override fun connect(mode: String) = Connection(FakeProvider(mode, prompts).also { fake = it }, Tool("fake"))
    override fun received() = prompts.toList()
    override fun stillRunning() = fake.running
}

/** Runs a provider against `stand-ins/tool.py`, which copies the documented behaviour of the real tool. */
abstract class StandInContract(private val program: String) : ProviderContract() {
    @get:Rule val folder = TemporaryFolder()
    private val log by lazy { folder.newFolder("log") }
    protected abstract fun provider(environment: Map<String, String>): ExplanationProvider

    override fun connect(mode: String): Connection {
        val copy = File(folder.root, program)
        if (!copy.exists()) {
            File(System.getProperty("diffmap.testData"), "stand-ins/tool.py").copyTo(copy)
            copy.setExecutable(true)
        }
        return Connection(provider(mapOf("STAND_IN" to mode, "STAND_IN_LOG" to log.path)), Tool(copy.path, arguments))
    }

    protected open val arguments = emptyList<String>()

    protected fun runs() = log.listFiles().orEmpty().filter { it.length() > 0 }.sortedBy { it.name }.map { Json.parseToJsonElement(it.readText()).jsonObject }
    protected fun argumentsOf(run: Int) = runs()[run].getValue("args").jsonArray.map { it.jsonPrimitive.content }
    override fun received() = runs().map { it.getValue("prompt").jsonPrimitive.content }
    override fun stillRunning() = ProcessHandle.of(runs().last().getValue("pid").jsonPrimitive.int.toLong()).map { it.isAlive }.orElse(false)

    @Test fun `it runs in an empty folder that is gone afterwards`() {
        runBlocking { connect("good").let { it.provider.ask(it.tool, "hello", ANSWER_SCHEMA) } }
        val run = runs().single()
        assertEquals(0, run.getValue("files").jsonArray.size)
        assertFalse(File(run.getValue("folder").jsonPrimitive.content).exists())
    }

    @Test fun `a program that is not there is a clear error`() {
        val error = assertThrows(ExplanationException::class.java) {
            runBlocking { provider(emptyMap()).ask(Tool("/no/such/program"), "hello", ANSWER_SCHEMA) }
        }
        assertTrue(error.message, error.message!!.contains("/no/such/program"))
    }
}

class ClaudeCodeProviderTest : StandInContract("claude") {
    override fun provider(environment: Map<String, String>) = ClaudeCodeProvider(environment)

    @Test fun `its tools, settings and history are off`() {
        runBlocking { connect("good").let { it.provider.ask(it.tool, "hello", ANSWER_SCHEMA) } }
        val arguments = argumentsOf(0)
        assertEquals("", arguments[arguments.indexOf("--tools") + 1])
        assertTrue(arguments.containsAll(listOf("-p", "--strict-mcp-config", "--safe-mode", "--no-session-persistence")))
        assertFalse("The code goes in through stdin", arguments.any { "hello" in it })
    }

    @Test fun `being signed out is explained`() {
        val error = assertThrows(ExplanationException::class.java) { runBlocking { connect("signed-out").let { it.provider.check(it.tool) } } }
        assertTrue(error.message, error.message!!.contains("signed in"))
    }
}

class CopilotProviderTest : StandInContract("copilot") {
    override fun provider(environment: Map<String, String>) = CopilotProvider(environment)

    @Test fun `its tools are off and the prompt is only piped in`() {
        runBlocking { connect("good").let { it.provider.ask(it.tool, "hello", ANSWER_SCHEMA) } }
        val arguments = argumentsOf(0)
        assertTrue(arguments.containsAll(listOf("-s", "--no-ask-user", "--available-tools=none", "--disable-builtin-mcps", "--no-custom-instructions")))
        assertFalse(arguments.any { it == "-p" || it.startsWith("--prompt") || "hello" in it })
    }
}

class CodexProviderTest : StandInContract("codex") {
    override fun provider(environment: Map<String, String>) = CodexProvider(environment)

    @Test fun `its tools, settings and history are off`() {
        runBlocking { connect("good").let { it.provider.ask(it.tool, "hello", ANSWER_SCHEMA) } }
        val arguments = argumentsOf(0)
        val off = arguments.zipWithNext().filter { it.first == "--disable" }.map { it.second }
        assertTrue("Each of these could read files or reach other services", off.containsAll(listOf("shell_tool", "unified_exec", "code_mode_host", "apps", "plugins")))
        assertEquals("read-only", arguments[arguments.indexOf("--sandbox") + 1])
        assertTrue(arguments.containsAll(listOf("--ephemeral", "--ignore-user-config", "web_search=\"disabled\"", "approval_policy=\"never\"")))
        assertFalse("The code goes in through stdin", arguments.any { "hello" in it })
    }

    @Test fun `being signed out is explained`() {
        val error = assertThrows(ExplanationException::class.java) { runBlocking { connect("signed-out").let { it.provider.check(it.tool) } } }
        assertTrue(error.message, error.message!!.contains("signed in"))
    }

    @Test fun `an error does not repeat the code`() {
        val error = assertThrows(ExplanationException::class.java) { runBlocking { connect("fails").let { it.provider.ask(it.tool, "int f() { }", ANSWER_SCHEMA) } } }
        assertEquals("Codex could not answer. The service is not available", error.message)
    }
}

class CustomCommandProviderTest : StandInContract("my-tool") {
    override val arguments = listOf("--first", "two words; echo \$HOME")
    override fun provider(environment: Map<String, String>) = CustomCommandProvider(environment)

    @Test fun `arguments reach the program untouched by any shell`() {
        runBlocking { connect("good").let { it.provider.ask(it.tool, "hello", ANSWER_SCHEMA) } }
        assertEquals(arguments, argumentsOf(0))
    }
}
