package dev.codemap.rider

import com.intellij.openapi.project.Project
import com.intellij.openapi.vfs.LocalFileSystem
import com.intellij.openapi.vfs.VirtualFile
import dev.codemap.analysis.CaretStart
import dev.codemap.analysis.Location
import dev.codemap.analysis.RemoteBox
import dev.codemap.analysis.RemoteCallers
import dev.codemap.analysis.RemoteCalls
import dev.codemap.analysis.RemoteFile
import dev.codemap.analysis.RemoteImplementations
import dev.codemap.analysis.RemoteLanguage
import dev.codemap.analysis.RemoteVersion
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObjectBuilder
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.decodeFromJsonElement
import kotlinx.serialization.json.encodeToJsonElement
import kotlinx.serialization.json.put

private val JSON = Json { ignoreUnknownKeys = true }

/** C#, as Rider's own program reads it. The questions are answered in `rider/Answers.cs`. */
internal class CSharpLanguage : RemoteLanguage {
    @Serializable
    private class Start(val member: String? = null, val options: List<Option> = emptyList())

    @Serializable
    private class Option(val id: String, val signature: String, val offset: Int)

    @Serializable
    private class Place(val path: String? = null, val offset: Int = 0)

    override val name get() = "C#"
    override fun handles(path: String) = path.endsWith(".cs", ignoreCase = true)

    override suspend fun read(project: Project, versions: List<RemoteVersion>): List<RemoteFile?> =
        project.ask("read") { put("versions", JSON.encodeToJsonElement(versions)) }

    override suspend fun members(project: Project, ids: List<String>): List<RemoteBox?> = project.ask("members") { putIds(ids) }

    override suspend fun calls(project: Project, ids: List<String>): List<RemoteCalls?> = project.ask("calls") { putIds(ids) }

    override suspend fun callers(project: Project, ids: List<String>, limit: Int): List<RemoteCallers?> =
        project.ask("callers") { putIds(ids); put("limit", limit) }

    override suspend fun implementations(project: Project, ids: List<String>, limit: Int): List<RemoteImplementations?> =
        project.ask("implementations") { putIds(ids); put("limit", limit) }

    override suspend fun startAt(project: Project, file: VirtualFile, offset: Int): CaretStart {
        val start = project.ask<Start>("start") { put("path", file.path); put("offset", offset) }
        return when {
            start.member != null -> CaretStart.Member(start.member)
            start.options.isNotEmpty() -> CaretStart.Choose(start.options.map { CaretStart.Option(it.id, it.signature, it.offset) })
            else -> CaretStart.Nothing
        }
    }

    override suspend fun locate(project: Project, id: String): Location? {
        val place = project.ask<Place>("locate") { put("id", id) }
        return place.path?.let(LocalFileSystem.getInstance()::findFileByPath)?.let { Location(it, place.offset) }
    }

    private suspend inline fun <reified T> Project.ask(question: String, crossinline details: JsonObjectBuilder.() -> Unit): T =
        JSON.decodeFromJsonElement(CSharpProgram.of(this).ask(buildJsonObject { put("ask", question); details() }))

    private fun JsonObjectBuilder.putIds(ids: List<String>) = put("ids", JSON.encodeToJsonElement(ids))
}
