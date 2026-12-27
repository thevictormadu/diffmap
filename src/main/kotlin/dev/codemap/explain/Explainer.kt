package dev.codemap.explain

interface Consent {
    fun givenTo(connection: Connection): Boolean
    fun give(connection: Connection)
}

/** Exactly what would be sent, and to whom. */
class Preview(val connection: Connection, val prompts: List<String>, val skipped: List<Skipped>, val masked: Int)

/** [rejected] counts answers about ids nobody asked about. [missing] counts methods that got no answer. */
class Outcome(val explained: Int, val rejected: Int, val missing: Int, val skipped: List<Skipped>)

/**
 * The only way to a provider. Nothing is sent until the developer has seen it and agreed.
 * [confirm] shows a preview and says whether to go on. With [always] it is shown every time.
 */
class Explainer(private val consent: Consent, private val always: Boolean = false, private val confirm: suspend (Preview) -> Boolean) {

    /** Hands over each batch as it arrives. Returns null when the developer said no. */
    suspend fun explain(connection: Connection, prepared: Prepared, found: suspend (Map<String, Explanation>) -> Unit): Outcome? {
        if (prepared.batches.isEmpty()) {
            val reasons = prepared.skipped.map { it.reason }.distinct()
            throw ExplanationException("There is nothing to explain" + if (reasons.isEmpty()) "." else ": the code ${reasons.joinToString(" or ")}.")
        }
        if (always || !consent.givenTo(connection)) {
            if (!confirm(Preview(connection, prepared.batches.map { it.prompt }, prepared.skipped, prepared.masked))) return null
            consent.give(connection)
        }
        var explained = 0
        var rejected = 0
        for (batch in prepared.batches) {
            val reply = ask(connection, batch)
            rejected += reply.rejected
            explained += reply.accepted.size
            found(reply.accepted.associate { it.id to Explanation(batch.hashes.getValue(it.id), connection.provider.name, it.summary, it.warning) })
        }
        return Outcome(explained, rejected, prepared.batches.sumOf { it.hashes.size } - explained, prepared.skipped)
    }

    /** A reply that cannot be read is asked for once more, with the same words the developer saw. */
    private suspend fun ask(connection: Connection, batch: Batch): Reply {
        repeat(2) {
            readReply(connection.provider.ask(connection.tool, batch.prompt), batch.hashes.keys)?.let { return it }
        }
        throw ExplanationException("The reply from ${connection.provider.name} could not be read. It was asked twice.")
    }
}

/** Asks about one made-up method, so it needs no consent. Returns what the tool said. */
suspend fun tryOut(connection: Connection): String {
    connection.provider.check(connection.tool)
    val sample = MethodSource("Sample#add(int, int)", "Sample.java", "", "int add(int a, int b) {\n    return a + b;\n}", emptyList())
    val batch = prepare(listOf(sample), null, Excludes("")).batches.single()
    val reply = readReply(connection.provider.ask(connection.tool, batch.prompt), batch.hashes.keys)
    return reply?.accepted?.single()?.summary ?: throw ExplanationException("${connection.provider.name} answered, but not in the shape that was asked for.")
}
