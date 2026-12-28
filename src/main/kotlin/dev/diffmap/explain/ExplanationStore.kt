package dev.diffmap.explain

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
        if (file == null) return
        file.parent.createDirectories()
        val next = Files.createTempFile(file.parent, "explanations", ".json")
        next.writeText(Json.encodeToString(Saved.serializer(), Saved(kept)))
        Files.move(next, file, StandardCopyOption.REPLACE_EXISTING)
    }

    @Synchronized
    fun clear() {
        kept.clear()
        file?.deleteIfExists()
    }

    private fun read(): LinkedHashMap<String, Explanation> = try {
        if (file != null && file.exists()) LinkedHashMap(Json.decodeFromString(Saved.serializer(), file.readText()).explanations) else LinkedHashMap()
    } catch (_: SerializationException) {
        LinkedHashMap()
    } catch (_: IOException) {
        LinkedHashMap()
    }
}
