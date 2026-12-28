package dev.diffmap.analysis

import com.intellij.openapi.project.Project
import com.intellij.openapi.vfs.VirtualFile
import dev.diffmap.attention.attentionOf
import dev.diffmap.model.Certainty
import dev.diffmap.model.ClassKind
import dev.diffmap.model.MapClass
import dev.diffmap.model.MapEdge
import dev.diffmap.model.MapFile
import dev.diffmap.model.MapMember
import dev.diffmap.model.MemberKind
import dev.diffmap.model.Status
import java.nio.file.Path
import java.util.concurrent.ConcurrentHashMap
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope

internal class RemoteHandle(id: String, kind: MemberKind, val language: RemoteLanguage) : Handle(id, kind)

/** Asks the program that reads a [RemoteLanguage]. Its answers are kept for as long as the map is, because each question is a trip. */
internal class RemoteSource(
    private val project: Project, private val language: RemoteLanguage, private val root: VirtualFile, private val labels: Labels,
) : CodeSource {
    private class Answers<T : Any>(private val parts: (List<String>) -> List<List<String>> = ::listOf, private val ask: suspend (List<String>) -> List<T?>) {
        private val known: MutableMap<String, T> = ConcurrentHashMap()

        suspend fun prepare(ids: Collection<String>) {
            val missing = ids.distinct().filter { it !in known }
            if (missing.isEmpty()) return
            coroutineScope {
                parts(missing).map { part ->
                    async {
                        val answers = ask(part)
                        check(answers.size == part.size) { "Asked about ${part.size} members and got ${answers.size} answers." }
                        part.zip(answers).forEach { (id, answer) -> if (answer != null) known[id] = answer }
                    }
                }.awaitAll()
            }
        }

        suspend fun get(id: String): T? = known[id] ?: run { prepare(listOf(id)); known[id] }
        fun remember(id: String, answer: T) = known.putIfAbsent(id, answer)
    }

    private val members = Answers { language.members(project, it) }
    private val calls = Answers { ids -> language.calls(project, ids).onEach { it?.edges?.forEach { edge -> remember(edge.to) } } }
    private val callers = Answers(::partsOf) { ids -> language.callers(project, ids, MAX_CALLER_REFERENCES).onEach { it?.callers?.forEach(::remember) } }
    private val implementations = Answers { ids -> language.implementations(project, ids, MAX_IMPLEMENTATIONS).onEach { it?.members?.forEach(::remember) } }

    private fun remember(box: RemoteBox) {
        if (box.member != null) members.remember(box.id, box)
    }

    override suspend fun prepareSearch(handles: List<Handle>) = callers.prepare(handles.map { it.id })
    override suspend fun prepareCalls(handles: List<Handle>) = calls.prepare(handles.map { it.id })
    override suspend fun prepareImplementations(handles: List<Handle>) = implementations.prepare(handles.map { it.id })

    override suspend fun handlesOf(members: List<Pair<MapMember, String>>): List<Handle> {
        this.members.prepare(members.map { it.first.id })
        return members.mapNotNull { (member) -> this.members.get(member.id)?.let(::handleTo) }
    }

    override suspend fun box(handle: Handle): Box? = members.get(handle.id)?.let(::box)

    override suspend fun calls(from: Handle): Calls? = calls.get(from.id)?.let { found ->
        Calls(found.edges.map { Call(it.to.id, box(it.to), it.kind, it.certainty, it.order, it.context, it.callSites) }, found.unresolved, found.libraryCalls)
    }

    override suspend fun search(to: Handle): Search? = callers.get(to.id)?.let { Search(it.callers.map(::handleTo), it.viaParent, it.complete) }

    override suspend fun calling(to: Handle, search: Search): List<Pair<Box, List<MapEdge>>> {
        val others = search.callers.filter { it.id != to.id }
        prepareCalls(others)
        return others.mapNotNull { caller ->
            val from = calls.get(caller.id)?.edges.orEmpty()
            fun arrows(certainty: Certainty?, leads: (String) -> Boolean) = from.filter { leads(it.to.id) }
                .map { MapEdge(caller.id, to.id, it.kind, certainty ?: it.certainty, it.order, it.context, it.callSites) }
            val edges = arrows(null) { it == to.id }.ifEmpty { arrows(Certainty.POSSIBLE) { it in search.viaParent } }
            if (edges.isEmpty()) null else box(caller)?.let { it to edges }
        }
    }

    override suspend fun implementations(of: Handle, onlySingle: Boolean): Implementing? = implementations.get(of.id)?.let { found ->
        Implementing(found.count, if (onlySingle && found.count != 1) emptyList() else found.members.map(::box))
    }

    override suspend fun hasBody(handle: Handle): Boolean = members.get(handle.id)?.member?.hasBody == true

    override suspend fun steps(handles: List<Handle>): List<Step> {
        members.prepare(handles.map { it.id })
        return handles.mapNotNull { members.get(it.id)?.let(::stepTo) }
    }

    override suspend fun follow(from: Handle): Followed? {
        val box = members.get(from.id) ?: return null
        val called = calls.get(from.id)?.edges.orEmpty().filter { it.to.member != null }
            .map { stepTo(it.to) to MapEdge(from.id, it.to.id, it.kind, it.certainty, it.order, it.context, it.callSites) }
        val implementing = implementations.get(from.id)?.members.orEmpty().map { stepTo(it) to implementedBy(from.id, it.id) }
        return Followed(box(box), called + implementing)
    }

    /** What is on the map may have been edited since, so the code is always read again. */
    override suspend fun sourceOf(shown: MapMember, path: String, handle: Handle?): Source? {
        val file = language.read(project, listOf(RemoteVersion(absolute(root, path), labels.texts[path]))).single()
        val member = file?.classes?.flatMap { it.members }?.firstOrNull { it.id == shown.id && it.hash == shown.contentHash } ?: return null
        val called = handle?.let { calls.get(it.id) }?.edges.orEmpty().filter { it.to.member != null }.map { callerOf(box(it.to), withType = true) }
        return Source(path, member.hash, member.code, called.distinctBy { it.id }, language.name)
    }

    override suspend fun locate(handle: Handle): Location? = language.locate(project, handle.id)
    override suspend fun locate(cls: MapClass): Location? = language.locate(project, cls.id)

    private fun handleTo(box: RemoteBox) = RemoteHandle(box.id, box.member!!.kind, language)
    private fun stepTo(box: RemoteBox) = Step(handleTo(box), box.member!!.entryLabel, box.file.test)

    private fun box(from: RemoteBox): Box {
        val path = from.file.path.removePrefix("${root.path}/")
        val member = from.member
        return Box(
            labels.files[path] ?: from.file.toMapFile(path, Status.EXISTING),
            from.classes.map { labels.classes[it.id] ?: MapClass(it.id, path, it.parentId, it.name, it.kind, abstract = it.kind == ClassKind.CLASS && it.isAbstract) },
            member?.let {
                labels.members[it.id] ?: MapMember(
                    it.id, it.classId, it.kind, it.signature, Status.EXISTING, contentHash = it.hash, returns = it.returns,
                    attention = attentionOf(if (from.file.test) emptyList() else it.reasons),
                )
            },
            member?.let { handleTo(from) },
        )
    }
}

private const val PARTS = 4
private const val WORTH_PARTING = 20

/**
 * A program searches on one processor, so a long search for callers is asked in parts, at the same time. Members with the same
 * name stay together, because a search looks at every place that has the name.
 */
internal fun partsOf(ids: List<String>): List<List<String>> {
    if (ids.size < WORTH_PARTING) return listOf(ids)
    val parts = List(PARTS) { mutableListOf<String>() }
    ids.groupBy { it.substringAfterLast('#').substringBefore('(') }.values.sortedByDescending { it.size }
        .forEach { same -> parts.minBy { it.size } += same }
    return parts.filter { it.isNotEmpty() }
}

/** A file outside the repository is on the map with its whole path already. */
internal fun absolute(root: VirtualFile, path: String) = if (Path.of(path).isAbsolute) path else "${root.path}/$path"

internal fun RemoteFile.toMapFile(path: String, status: Status, alsoUnstaged: Boolean = false) =
    MapFile(path, path = path, status = status, alsoUnstaged = alsoUnstaged, test = test, packageName = packageName, module = module, layer = layer, onlyClass = onlyClass, classNames = classNames)
