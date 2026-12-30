package dev.diffmap.explain

import com.intellij.platform.util.progress.reportSequentialProgress

interface Consent {
    fun givenTo(connection: Connection): Boolean
    fun give(connection: Connection)
}

/** Exactly what would be sent, and to whom. */
class Preview(val connection: Connection, val prompts: List<String>, val skipped: List<Skipped>, val masked: Int)

/** [rejected] counts answers about ids nobody asked about. [missing] counts what got no answer. */
class Outcome(val explained: Int, val rejected: Int, val missing: Int, val skipped: List<Skipped>)

/**
 * The only way to a provider. Nothing is sent until the developer has seen it and agreed.
 * [confirm] shows a preview and says whether to go on. With [always] it is shown every time.
 * [during] runs around the asking itself, so after the consent.
 */
class Explainer(
    private val consent: Consent, private val always: Boolean = false, private val during: suspend (suspend () -> Unit) -> Unit = { it() },
    private val confirm: suspend (Preview) -> Boolean,
) {

    /** Hands over each batch as it arrives. Returns null when the developer said no. */
    suspend fun explain(connection: Connection, prepared: Prepared, found: suspend (Map<String, Explanation>) -> Unit): Outcome? {
        if (prepared.batches.isEmpty()) {
            val reasons = prepared.skipped.map { it.reason }.distinct()
            throw ExplanationException("There is nothing to explain" + if (reasons.isEmpty()) "." else ": the code ${reasons.joinToString(" or ")}.")
        }
        return agreed(Preview(connection, prepared.batches.map { it.prompt }, prepared.skipped, prepared.masked)) { askAll(connection, prepared, found) }
    }

    /** Asks what differs between a task and the change made for it. Returns null when the developer said no. */
    suspend fun compare(connection: Connection, prepared: PreparedComparison): Compared? {
        if (prepared.ids.isEmpty()) throw ExplanationException("There is nothing to compare: ${prepared.skipped.map { it.reason }.distinct().joinToString(" or ").ifEmpty { "no changes" }}.")
        return agreed(Preview(connection, listOf(prepared.prompt), prepared.skipped, prepared.masked)) {
            twice(connection, prepared.prompt, COMPARISON_SCHEMA) { readComparison(it, prepared, connection.provider.name) }
        }
    }

    /** Asks what a whole change did. Returns null when the developer said no. */
    suspend fun summarise(connection: Connection, prepared: PreparedSummary): Summarised? {
        if (prepared.ids.isEmpty()) throw ExplanationException("There is nothing to summarise: ${prepared.skipped.map { it.reason }.distinct().joinToString(" or ").ifEmpty { "no changes" }}.")
        return agreed(Preview(connection, listOf(prepared.prompt), prepared.skipped, prepared.masked)) {
            twice(connection, prepared.prompt, SUMMARY_SCHEMA) { readSummary(it, prepared.ids) }
        }
    }

    private suspend fun <T : Any> agreed(preview: Preview, send: suspend () -> T): T? {
        if (always || !consent.givenTo(preview.connection)) {
            if (!confirm(preview)) return null
            consent.give(preview.connection)
        }
        lateinit var result: T
        during { result = send() }
        return result
    }

    private suspend fun askAll(connection: Connection, prepared: Prepared, found: suspend (Map<String, Explanation>) -> Unit): Outcome {
        var explained = 0
        var rejected = 0
        suspend fun askOne(batch: Batch) {
            val reply = ask(connection, batch)
            rejected += reply.rejected
            explained += reply.accepted.size
            found(reply.accepted.associate { it.id to Explanation(batch.hashes.getValue(it.id), connection.provider.name, it.summary, it.warning) })
        }
        val batches = prepared.batches
        // With one request there is no way to tell how far it is.
        if (batches.size == 1) askOne(batches.single())
        else reportSequentialProgress(batches.size) { progress ->
            batches.forEachIndexed { i, batch -> progress.itemStep("Request ${i + 1} of ${batches.size}") { askOne(batch) } }
        }
        return Outcome(explained, rejected, prepared.batches.sumOf { it.hashes.size } - explained, prepared.skipped)
    }

    private suspend fun ask(connection: Connection, batch: Batch) = twice(connection, batch.prompt, ANSWER_SCHEMA) { readReply(it, batch.hashes.keys) }

    /** A reply that cannot be read is asked for once more, with the same words the developer saw. */
    private suspend fun <T : Any> twice(connection: Connection, prompt: String, schema: String, read: (String) -> T?): T {
        repeat(2) { read(connection.provider.ask(connection.tool, prompt, schema))?.let { return it } }
        throw ExplanationException("The reply from ${connection.provider.name} could not be read. It was asked twice.")
    }
}

/** Asks about one made-up method, so it needs no consent. Returns what the tool said. */
suspend fun tryOut(connection: Connection): String {
    connection.provider.check(connection.tool)
    val sample = MethodSource("Sample#add(int, int)", "Sample.java", "", "int add(int a, int b) {\n    return a + b;\n}", emptyList(), language = "Java")
    val batch = prepare(listOf(sample), null, Excludes("")).batches.single()
    val reply = readReply(connection.provider.ask(connection.tool, batch.prompt, ANSWER_SCHEMA), batch.hashes.keys)
    return reply?.accepted?.single()?.summary ?: throw ExplanationException("${connection.provider.name} answered, but not in the shape that was asked for.")
}
