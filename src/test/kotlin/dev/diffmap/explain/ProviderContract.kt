package dev.diffmap.explain

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

/** What every provider must do. The same tests run for all of them, so none can be special. */
abstract class ProviderContract {
    /** [mode] is one of those in `stand-ins/tool.py`. */
    abstract fun connect(mode: String): Connection

    /** The prompts that reached the tool. */
    abstract fun received(): List<String>

    /** Whether a request that was given up is still running. */
    abstract fun stillRunning(): Boolean

    protected val method = MethodSource("shop.A#f(int)", "src/shop/A.java", "h1", "int f(int n) { return n; }", listOf(Called("B.g()", "src/shop/B.java")))
    private val consent = TestConsent()

    private fun explain(mode: String, sources: List<MethodSource> = listOf(method), confirm: (Preview) -> Boolean = { true }): Pair<Map<String, Explanation>, Outcome?> =
        runBlocking {
            val found = mutableMapOf<String, Explanation>()
            val outcome = Explainer(consent) { confirm(it) }.explain(connect(mode), prepare(sources, null, Excludes(""))) { found += it }
            found to outcome
        }

    @Test fun `a method is explained and carries the provider's name`() {
        val (found, _) = explain("good")
        val name = connect("good").provider.name
        assertEquals(mapOf(method.id to Explanation("h1", name, "Explains shop.A#f(int).", null)), found)
        assertTrue(received().single().contains(method.code))
    }

    @Test fun `nothing is sent before consent`() {
        var shown: Preview? = null
        val (found, outcome) = explain("good") { shown = it; false }
        assertEquals(null, outcome)
        assertTrue(found.isEmpty())
        assertEquals(emptyList<String>(), received())
        assertFalse(consent.given)
        assertTrue(shown!!.prompts.single().contains(method.code))
    }

    @Test fun `exactly what was shown is sent, and it is only asked once`() {
        val shown = mutableListOf<String>()
        explain("good") { shown += it.prompts; true }
        explain("good") { throw AssertionError("Asked again") }
        assertEquals(shown + shown, received())
    }

    @Test fun `a made-up method id is rejected`() {
        val (found, outcome) = explain("invented")
        assertEquals(setOf(method.id), found.keys)
        assertEquals(1, outcome!!.rejected)
    }

    @Test fun `a reply in the wrong shape is tried once more`() {
        assertEquals(setOf(method.id), explain("broken-once").first.keys)
        assertEquals(2, received().size)
    }

    @Test fun `a second wrong reply is a clear error`() {
        val error = assertThrows(ExplanationException::class.java) { explain("broken") }
        assertTrue(error.message, error.message!!.contains("could not be read"))
        assertEquals(2, received().size)
    }

    @Test fun `a failure says what the tool said`() {
        val error = assertThrows(ExplanationException::class.java) { explain("fails") }
        assertTrue(error.message, error.message!!.contains("not available"))
    }

    @Test fun `a task is compared, and an invented id is not shown`() {
        val asked = prepareComparison("Add a limit", listOf(ChangedFile("src/shop/A.java", "changed", "+int g() { }", 0, mapOf(method.id to "changed"))), Excludes(""))
        fun compare(mode: String, yes: Boolean) = runBlocking { Explainer(consent, always = true) { yes }.compare(connect(mode), asked) }
        assertEquals("No without a yes", null, compare("good", false))
        assertEquals(emptyList<String>(), received())
        val compared = compare("invented", true)!!
        assertEquals(listOf(Missing("Add a limit", "Is this done?")), compared.askedNotFound)
        assertEquals(listOf(Unasked(method.id, "Why ${method.id}?")), compared.foundNotAsked)
        assertEquals(1, compared.rejected)
        assertEquals(listOf(asked.prompt), received())
    }

    @Test fun `a change is summarised, and an invented id is not shown`() {
        val asked = prepareSummary(listOf(ChangedFile("src/shop/A.java", "changed", "+int g() { }", 0, mapOf(method.id to "changed"))), listOf("Add g"), Excludes(""))
        fun summarise(mode: String, yes: Boolean) = runBlocking { Explainer(consent, always = true) { yes }.summarise(connect(mode), asked) }
        assertEquals("No without a yes", null, summarise("good", false))
        assertEquals(emptyList<String>(), received())
        val said = summarise("invented", true)!!
        assertEquals("Changes 1 things.", said.overview)
        assertEquals(listOf(listOf(method.id)), said.items.map { it.ids })
        assertEquals(1, said.rejected)
        assertEquals(listOf(asked.prompt), received())
    }

    @Test fun `a request can be cancelled`() = runBlocking {
        val job = CoroutineScope(Dispatchers.Default).launch {
            Explainer(consent) { true }.explain(connect("slow"), prepare(listOf(method), null, Excludes(""))) { }
        }
        withTimeout(15_000) { while (received().isEmpty()) delay(20) }
        withTimeout(5_000) { job.cancelAndJoin() }
        withTimeout(5_000) { while (stillRunning()) delay(20) }
    }
}

class TestConsent : Consent {
    var given = false
    override fun givenTo(connection: Connection) = given
    override fun give(connection: Connection) { given = true }
}
