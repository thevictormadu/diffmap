package dev.codemap

import dev.codemap.analysis.RemoteConnection
import dev.codemap.changes.ChangesException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import kotlinx.serialization.json.JsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.seconds
import kotlin.time.measureTime

/** What the developer is told when our part of another program is slow, missing or lost. */
class RemoteConnectionTest {
    private val ready = MutableStateFlow(true)
    private val connected = MutableStateFlow(true)
    private var send: suspend (String) -> String = { """{"answer":$it}""" }
    private val connection = RemoteConnection("C#", "Rider", ready, connected, 100.milliseconds) { send(it) }

    private fun ask() = runBlocking { withTimeout(10.seconds) { connection.ask(JsonPrimitive("hello")) } }
    private fun failure() = assertThrows(ChangesException::class.java) { ask() }.message.orEmpty()

    @Test
    fun `a question gets its answer`() = assertEquals(JsonPrimitive("hello"), ask())

    @Test
    fun `a slow start of the program is waited for, however long it takes`() = runBlocking {
        ready.value = false
        connected.value = false
        val answer = async { connection.ask(JsonPrimitive("hello")) }
        delay(400)
        assertFalse("It gave up while the program was still starting", answer.isCompleted)
        ready.value = true
        connected.value = true
        assertEquals(JsonPrimitive("hello"), withTimeout(10.seconds) { answer.await() })
    }

    @Test
    fun `a part that never connects is reported, and says the other languages still work`() {
        connected.value = false
        val message = failure()
        assertTrue(message, "could not start" in message && "Other languages still work" in message)
    }

    @Test
    fun `the long wait happens once, and a later connection is still noticed`() {
        connected.value = false
        val patient = RemoteConnection("C#", "Rider", ready, connected, 1.seconds) { send(it) }
        fun ask() = runBlocking { withTimeout(10.seconds) { patient.ask(JsonPrimitive("hello")) } }
        assertThrows(ChangesException::class.java) { ask() }
        val again = measureTime { assertThrows(ChangesException::class.java) { ask() } }
        assertTrue("$again", again < 500.milliseconds)
        connected.value = true
        assertEquals(JsonPrimitive("hello"), ask())
    }

    @Test
    fun `a connection lost during a question ends it`() = runBlocking {
        val asked = CompletableDeferred<Unit>()
        send = { asked.complete(Unit); awaitCancellation() }
        val result = async { runCatching { connection.ask(JsonPrimitive("hello")) } }
        asked.await()
        connected.value = false
        val failure = withTimeout(10.seconds) { result.await() }.exceptionOrNull()
        assertTrue("$failure", failure is ChangesException && "closed the connection" in failure.message.orEmpty())
    }

    @Test
    fun `what went wrong in the other program is passed on`() {
        send = { """{"error":"It broke"}""" }
        assertTrue(failure(), "It broke" in failure())
    }

    @Test
    fun `an empty answer is a failure, not an empty map`() {
        send = { "{}" }
        assertTrue(failure(), "empty answer" in failure())
    }
}
