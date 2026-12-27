package dev.codemap.analysis

import dev.codemap.changes.ChangesException
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.selects.select
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonElement
import kotlin.time.Duration
import kotlin.time.Duration.Companion.seconds

/** How long our part of the other program may take to connect once that program itself is running. */
private val CONNECT_LIMIT = 20.seconds

/**
 * Asks our part of another program one question at a time or several at once, and never leaves the developer waiting for
 * an answer that cannot come. [ready] is whether the program itself is running, and [connected] whether our part of it is.
 */
internal class RemoteConnection(
    private val language: String, private val program: String,
    private val ready: Flow<Boolean>, private val connected: Flow<Boolean>, private val limit: Duration = CONNECT_LIMIT,
    private val send: suspend (String) -> String,
) {
    @Serializable
    private class Reply(val answer: JsonElement? = null, val error: String? = null)

    /** After one long wait for nothing, nobody has to sit through another. It still connects if it comes up later. */
    @Volatile
    private var gaveUp = false

    suspend fun ask(question: JsonElement): JsonElement {
        // Opening a large solution can take minutes, and that is no failure.
        ready.first { it }
        val isConnected = if (gaveUp) connected.first() else withTimeoutOrNull(limit) { connected.first { it } } ?: false
        gaveUp = !isConnected
        if (!isConnected) {
            throw ChangesException(
                "$language needs a part of Code Map that runs inside $program, and it could not start. It may not fit this version of $program. " +
                    "Look for a newer Code Map. Other languages still work.",
            )
        }
        val reply = coroutineScope {
            val answer = async { send(question.toString()) }
            val lost = async { connected.first { !it } }
            select {
                answer.onAwait { it }
                lost.onAwait { throw ChangesException("$program closed the connection before it answered. Refresh to try again.") }
            }.also { lost.cancel() }
        }
        val read = JSON.decodeFromString<Reply>(reply)
        read.error?.let { throw ChangesException("$language code could not be read. $program said: $it") }
        return read.answer ?: throw ChangesException("$program sent an empty answer about $language.")
    }

    private companion object {
        val JSON = Json { ignoreUnknownKeys = true }
    }
}
