package dev.diffmap.explain

import kotlinx.serialization.KSerializer
import kotlinx.serialization.SerializationException
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import java.io.IOException
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.StandardCopyOption
import kotlin.io.path.createDirectories
import kotlin.io.path.deleteIfExists
import kotlin.io.path.exists
import kotlin.io.path.readText
import kotlin.io.path.writeText

/** [hash] is that of the code it describes, and [provider] the name of the tool that wrote it. */
@Serializable
data class Explanation(val hash: String, val provider: String, val summary: String, val warning: String?)

data class Found(val explanation: Explanation, val outOfDate: Boolean)

private const val MAX_KEPT = 5_000

/** The explanations of one project, kept in the IDE's own cache folder and never in the project. Without a [file] they are not saved. */
class ExplanationStore(private val file: Path?) {
    @Serializable
    private class Saved(val explanations: Map<String, Explanation>)

    private val kept: LinkedHashMap<String, Explanation> by lazy { read() }

    /** Reads the file ahead of the first question, which may come from the interface thread. */
    @Synchronized
    fun load() {
        kept.size
    }

    @Synchronized
    fun find(id: String, hash: String): Found? = kept[id]?.let { Found(it, it.hash != hash) }

    @Synchronized
    fun add(new: Map<String, Explanation>) {
        for ((id, explanation) in new) {
            kept.remove(id)
            kept[id] = explanation
        }
        while (kept.size > MAX_KEPT) kept.remove(kept.keys.first())
        file?.save(Saved.serializer(), Saved(kept))
    }

    @Synchronized
    fun clear() {
        kept.clear()
        file?.deleteIfExists()
    }

    private fun read() = LinkedHashMap(file?.load(Saved.serializer())?.explanations.orEmpty())
}

/** Written beside the file first, so that nobody finds half of it. */
internal fun <T> Path.save(serializer: KSerializer<T>, value: T) {
    parent.createDirectories()
    val next = Files.createTempFile(parent, "explanations", ".json")
    next.writeText(Json.encodeToString(serializer, value))
    Files.move(next, this, StandardCopyOption.REPLACE_EXISTING)
}

/** Null when there is no such file or it is damaged. */
internal fun <T> Path.load(serializer: KSerializer<T>): T? = try {
    if (exists()) Json.decodeFromString(serializer, readText()) else null
} catch (_: SerializationException) {
    null
} catch (_: IOException) {
    null
}
