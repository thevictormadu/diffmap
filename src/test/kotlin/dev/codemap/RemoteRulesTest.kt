package dev.codemap

import dev.codemap.analysis.RemoteFacts
import dev.codemap.attention.ordered
import dev.codemap.attention.remoteReasonsInChange
import java.nio.file.Path
import kotlin.io.path.readText
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** The rules that compare what another program says about two versions. */
class RemoteRulesTest {
    private val route = RemoteFacts("GET", listOf("/cakes"))

    private fun reasons(old: RemoteFacts?, new: RemoteFacts?, onClass: Boolean = false) = remoteReasonsInChange(old, new, onClass)

    @Test
    fun `the same facts give no reason`() {
        assertEquals(emptyList<String>(), reasons(route, RemoteFacts("GET", listOf("/cakes"))))
        assertEquals(emptyList<String>(), reasons(null, route))
        assertEquals("a check was added", emptyList<String>(), reasons(RemoteFacts(), RemoteFacts(validations = 1, conditions = 2)))
        assertEquals("the order says nothing", emptyList<String>(), reasons(RemoteFacts(access = listOf("a", "b")), RemoteFacts(access = listOf("b", "a"))))
        assertEquals("nobody else could use it", emptyList<String>(), reasons(RemoteFacts(), RemoteFacts(contract = "Money Pay()")))
    }

    @Test
    fun `each rule`() {
        assertEquals(listOf("Access rule changed"), reasons(RemoteFacts(access = listOf("Authorize")), RemoteFacts()))
        assertEquals(listOf("Transaction rule changed"), reasons(RemoteFacts(transactions = listOf("BeginTransaction")), RemoteFacts()))
        assertEquals(listOf("Validation removed"), reasons(RemoteFacts(validations = 2), RemoteFacts(validations = 1)))
        assertEquals(listOf("Condition removed"), reasons(RemoteFacts(conditions = 1), RemoteFacts()))
        assertEquals(listOf("Public signature changed"), reasons(RemoteFacts(contract = "Money Pay()"), RemoteFacts()))
        assertEquals(listOf("Endpoint path changed"), reasons(route, RemoteFacts("GET", listOf("/cake"))))
        assertEquals(listOf("Endpoint method changed"), reasons(route, RemoteFacts("PUT", listOf("/cakes"))))
        assertEquals(listOf("Endpoint removed"), reasons(route, RemoteFacts()))
        assertEquals(listOf("Endpoint path changed"), reasons(RemoteFacts(paths = listOf("/api")), RemoteFacts(), onClass = true))
    }

    @Test
    fun `reasons come in the usual order`() {
        val old = RemoteFacts("GET", listOf("/cakes"), listOf("Authorize"), validations = 1)
        assertEquals(listOf("Access rule changed", "Validation removed", "Endpoint path changed"), reasons(old, RemoteFacts("GET", listOf("/cake"))))
    }

    /** A reason with other words would be sorted wrongly and explained nowhere. */
    @Test
    fun `the C# half uses the words of every other language`() {
        val words = Regex("""private const string \w+ = "([^"]+)";""").findAll(Path.of("rider/LookHard.cs").readText()).map { it.groupValues[1] }.toList()
        assertEquals(8, words.size)
        val known = Path.of("src/main/kotlin/dev/codemap/attention/Reasons.kt").readText()
        assertTrue(ordered(words).toString(), words.all { "= \"$it\"" in known })
    }
}
