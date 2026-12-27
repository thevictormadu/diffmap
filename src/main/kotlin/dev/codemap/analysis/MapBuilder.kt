package dev.codemap.analysis

import com.intellij.openapi.application.ReadConstraint
import com.intellij.openapi.application.constrainedReadAction
import com.intellij.openapi.diagnostic.logger
import com.intellij.openapi.project.Project
import com.intellij.openapi.roots.ProjectFileIndex
import com.intellij.openapi.vfs.LocalFileSystem
import com.intellij.openapi.vfs.VfsUtil
import com.intellij.openapi.vfs.VfsUtilCore
import com.intellij.openapi.vfs.VirtualFile
import com.intellij.psi.PsiElement
import com.intellij.psi.PsiFile
import com.intellij.psi.PsiManager
import com.intellij.psi.SmartPointerManager
import com.intellij.psi.SmartPsiElementPointer
import com.intellij.psi.search.GlobalSearchScope
import dev.codemap.attention.UNTESTED
import dev.codemap.attention.attentionOf
import dev.codemap.attention.reasonsInCode
import dev.codemap.changes.ChangeSet
import dev.codemap.changes.Version
import dev.codemap.flow.CallSource
import dev.codemap.flow.Callee
import dev.codemap.flow.Callers
import dev.codemap.flow.FlowFinder
import dev.codemap.flow.entryLabel
import dev.codemap.lookUp
import dev.codemap.model.Certainty
import dev.codemap.model.ClassKind
import dev.codemap.model.EdgeKind
import dev.codemap.model.MapClass
import dev.codemap.model.MapEdge
import dev.codemap.model.MapFile
import dev.codemap.model.MapFlow
import dev.codemap.model.MapMember
import dev.codemap.model.MapModel
import dev.codemap.model.MemberKind
import dev.codemap.model.Status
import dev.codemap.model.UnresolvedCall
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.util.concurrent.ConcurrentHashMap

private val LOG = logger<MapBuilder>()

/** How long each part took, for the log. */
private class Times {
    private var last = System.nanoTime()
    private val parts = mutableListOf<String>()
    fun done(part: String) {
        val now = System.nanoTime()
        parts += "$part ${(now - last) / 1_000_000} ms"
        last = now
    }
    override fun toString() = parts.joinToString(", ")
}

/**
 * Builds the map from what each [LanguageAnalyzer] says about its code. One map can hold several languages.
 *
 * Work is split into many short read actions, so typing is never blocked and a cancelled map stops quickly.
 * A read action may run again from the start, so each one only returns plain data and pointers.
 */
class MapBuilder(private val project: Project) {
    /** Whether a file can be on the map. */
    fun handles(path: String): Boolean = canMap(path)

    /** The changed members, what they call and what calls them. */
    suspend fun mapChanges(changes: ChangeSet): CodeMap {
        val times = Times()
        val labels = compare(changes)
        times.done("compared")
        val map = GrowingMap(changes.root, labels, changes.otherFiles)
        map.addChanges()
        map.addAround(labels.members.values.filter { it.status != Status.DELETED }.lookUp { locate(changes.root, labels, it) }.filterNotNull())
        times.done("calls and callers")
        map.countImplementations()
        times.done("implementations")
        LOG.info("Analysed ${changes.files.size} files: $times")
        return map
    }

    /** What a map should start from when the caret is at [offset]. */
    suspend fun startAt(file: VirtualFile, offset: Int): CaretStart = read {
        val element = PsiManager.getInstance(project).findFile(file)?.findElementAt(offset) ?: return@read CaretStart.Nothing
        val member = enclosingMember(element)
        if (member != null && member.kind != MemberKind.FIELD) return@read CaretStart.Member(member.id)
        val cls = languageOf(element)?.enclosingClass(element) ?: return@read CaretStart.Nothing
        val methods = cls.members.filter { it.kind != MemberKind.FIELD }
        if (methods.isEmpty()) CaretStart.Nothing
        else CaretStart.Choose(methods.map { CaretStart.Option(it.id, it.signature, it.elements.first().textRange.startOffset) })
    }

    /** The method at [offset], one step of callers and two of callees. [uncommitted] supplies the change labels. */
    suspend fun mapFromCaret(file: VirtualFile, offset: Int, uncommitted: ChangeSet): CodeMap {
        val start = read {
            PsiManager.getInstance(project).findFile(file)?.findElementAt(offset)?.let(::enclosingMember)?.let(::pointerTo)
        } ?: throw IllegalArgumentException("There is no method at the caret.")
        val map = GrowingMap(uncommitted.root, compare(uncommitted, blame = false), 0, start.id)
        map.addMember(start)
        map.addCallers(start)
        // A property only reads or sets its field, so there is nothing further to follow.
        map.addOutgoing(start).filter { it.id != start.id && it.expandable }.forEach { map.addOutgoing(it) }
        map.countImplementations()
        return map
    }

    /** The code is read as the editor shows it, once indexes are ready. */
    private suspend fun <T> read(action: () -> T): T = constrainedReadAction(
        ReadConstraint.inSmartMode(project), ReadConstraint.withDocumentsCommitted(project), action = action,
    )

    // What changed

    /** [texts] holds the files whose version on the map is not the working one, such as staged files. */
    private class Labels(
        val files: Map<String, MapFile>, val classes: Map<String, MapClass>, val members: Map<String, MapMember>, val texts: Map<String, String>,
    )

    private class Compared(val file: MapFile, val classes: List<MapClass>, val members: List<MapMember>)

    /** Without [blame], the rules that look at the change itself are left out. */
    private suspend fun compare(changes: ChangeSet, blame: Boolean = true): Labels {
        val files = LinkedHashMap<String, MapFile>()
        val classes = LinkedHashMap<String, MapClass>()
        val members = LinkedHashMap<String, MapMember>()
        readAgain(changes)
        val all = changes.files.lookUp { change ->
            val path = change.newPath
            val status = when {
                change.old == null -> Status.NEW
                change.new == null -> Status.DELETED
                else -> Status.CHANGED
            }
            read {
                val language = languageFor(path)
                val oldLanguage = languageFor(change.oldPath) ?: language
                val old = change.old?.let { oldLanguage?.parse(it.text, changes.root, change.oldPath) }
                val new = when (val version = change.new) {
                    null -> null
                    is Version.Text -> language?.parse(version.text, changes.root, path)
                    Version.Working -> workingFile(changes.root, path)
                }
                fun classes(file: PsiFile?, of: LanguageAnalyzer?) = file?.let { of?.classesIn(it) }.orEmpty()
                val comparison = compare(classes(old, oldLanguage), classes(new, language), language.takeIf { it === oldLanguage })
                val place = placeOf(changes.root, path)
                val (file, itsLanguage) = if (new != null) new to language else old to oldLanguage
                Compared(
                    MapFile(
                        path, path = path, status = status, alsoUnstaged = change.alsoUnstaged, test = place.test,
                        packageName = file?.let { itsLanguage?.packageOf(it) }.orEmpty(), module = place.module,
                        layer = file?.let { itsLanguage?.layerOf(it) },
                    ),
                    comparison.classes.map { cls ->
                        val reasons = if (blame && !place.test) cls.reasons else emptyList()
                        MapClass(cls.id, path, cls.parentId, cls.name, cls.kind, cls.status, attentionOf(reasons), cls.hash, cls.abstract)
                    },
                    comparison.members.map { it.toMapMember(blame, place.test) },
                )
            }
        }
        for (compared in all) {
            files[compared.file.id] = compared.file
            compared.classes.forEach { classes[it.id] = it }
            compared.members.forEach { members[it.id] = it }
        }
        val texts = changes.files.mapNotNull { change -> (change.new as? Version.Text)?.let { change.newPath to it.text } }
        return Labels(files, classes, members, texts.toMap())
    }

    /** Files written outside the IDE may be unknown to it, or known with their old text. */
    private suspend fun readAgain(changes: ChangeSet) = withContext(Dispatchers.IO) {
        val folder = changes.root.toNioPath()
        val files = changes.files.filter { it.new != null }
            .mapNotNull { LocalFileSystem.getInstance().refreshAndFindFileByNioFile(folder.resolve(it.newPath)) }
        VfsUtil.markDirtyAndRefresh(false, false, false, *files.toTypedArray())
    }

    private fun ComparedMember.toMapMember(blame: Boolean, test: Boolean) = MapMember(
        member.id, member.classId, member.kind, member.signature, status, contentHash = member.hash, renamedFrom = renamedFrom,
        returns = member.returns,
        attention = if (test) null else attentionOf(
            (if (blame) reasons else emptyList()) + if (status == Status.DELETED) emptyList() else member.language.reasonsInCode(member),
        ),
    )

    private fun LanguageAnalyzer.parse(text: String, root: VirtualFile, path: String) = parse(project, text, path).asVersionOf("${root.path}/$path")

    /** Null when no language here can read it. */
    private fun workingFile(root: VirtualFile, path: String): PsiFile? =
        if (canMap(path)) root.findFileByRelativePath(path)?.let { PsiManager.getInstance(project).findFile(it) } else null

    private fun classesOf(root: VirtualFile, path: String): List<CodeClass> =
        workingFile(root, path)?.let { languageFor(path)?.classesIn(it) }.orEmpty()

    /** Finds a changed member in the working files, where its calls are resolved. */
    private suspend fun locate(root: VirtualFile, labels: Labels, member: MapMember): Pointer? = read {
        val path = labels.classes[member.classId]?.fileId ?: return@read null
        classesOf(root, path).firstOrNull { it.id == member.classId }?.members?.firstOrNull { it.id == member.id }?.let(::pointerTo)
    }

    // Looking things up again in each read action

    private class Pointer(
        val id: String, val kind: MemberKind, val language: LanguageAnalyzer, private val element: SmartPsiElementPointer<PsiElement>,
    ) {
        val expandable get() = kind == MemberKind.METHOD || kind == MemberKind.CONSTRUCTOR
        fun find(): CodeMember? = element.element?.let(language::memberOf)
    }

    private class Found(val callers: List<Pointer>, val viaParent: Set<String>, val complete: Boolean)

    private fun pointerTo(member: CodeMember) =
        Pointer(member.id, member.kind, member.language, SmartPointerManager.createPointer(member.elements.first()))

    /** Members only come from a language, so theirs is always known. */
    private val CodeMember.language get() = languageOf(elements.first())!!

    private fun inProject(element: PsiElement): Boolean {
        val file = element.containingFile?.virtualFile ?: return false
        val index = ProjectFileIndex.getInstance(project)
        val language = languageFor(file.path)
        return if (language?.inSourceFolders == false) index.isInContent(file) else index.isInSourceContent(file)
    }

    private fun outgoingFrom(member: CodeMember) = member.language.outgoingFrom(member, ::inProject)

    private fun implementationsOf(member: CodeMember, scope: GlobalSearchScope) = member.language.findImplementations(member, scope, MAX_IMPLEMENTATIONS)

    private class Place(val test: Boolean, val module: String)

    /** A deleted file is gone, but the folder it was in, or one above, still tells where it belonged. */
    private fun placeOf(root: VirtualFile, path: String): Place {
        val nearest = generateSequence(path) { it.substringBeforeLast('/', "").ifEmpty { null } }
            .firstNotNullOfOrNull { root.findFileByRelativePath(it) } ?: return Place(false, "")
        val index = ProjectFileIndex.getInstance(project)
        // Gradle imports the main and test code of one module as two.
        val module = index.getModuleForFile(nearest)?.name.orEmpty().removeSuffix(".main").removeSuffix(".test")
        return Place(index.isInTestSourceContent(nearest) || languageFor(path)?.isTest(path) == true, module)
    }

    // Collecting the map

    /** A box with everything around it, as plain data. */
    private class Box(val file: MapFile, val classes: List<MapClass>, val member: MapMember?, val pointer: Pointer?)

    private inner class GrowingMap(
        private val root: VirtualFile,
        private val labels: Labels,
        private val otherChangedFiles: Int,
        private val start: String? = null,
    ) : CodeMap {
        private val scope = GlobalSearchScope.projectScope(project)
        private val files = LinkedHashMap<String, MapFile>()
        private val classes = LinkedHashMap<String, MapClass>()
        private val members = LinkedHashMap<String, MapMember>()
        private val pointers = LinkedHashMap<String, Pointer>()
        private val edges = LinkedHashMap<Triple<String, String, EdgeKind>, MapEdge>()
        private val unresolved = LinkedHashSet<UnresolvedCall>()
        private val counted = mutableSetOf<String>()

        /** Searches that were done for the map, which the flows need too. */
        private val searched: MutableMap<String, Found> = ConcurrentHashMap()

        // Flows, and everything on them that may not be on the map yet
        private var flows: List<MapFlow>? = null
        private var flowsComplete = true
        private val parts: MutableMap<String, FlowPart> = ConcurrentHashMap()
        private val reachedBy = mutableMapOf<String, Set<String>>()

        override val model
            get() = MapModel(
                flows = flows.orEmpty(),
                flowsSearched = flows != null,
                flowsComplete = flowsComplete,
                files = files.values.toList(),
                classes = classes.values.toList(),
                members = members.values.toList(),
                edges = edges.values.toList(),
                unresolved = unresolved.toList(),
                start = start,
                otherChangedFiles = otherChangedFiles,
                languages = languageNames(),
            )

        fun addChanges() {
            files += labels.files
            members += labels.members
            val changed = labels.classes.values.filter { it.status != Status.EXISTING }.map { it.id }
            (changed + members.values.map { it.classId }).forEach { id ->
                generateSequence(labels.classes[id]) { labels.classes[it.parentClassId] }.forEach { classes.putIfAbsent(it.id, it) }
            }
        }

        suspend fun addMember(pointer: Pointer) {
            read { pointer.find()?.let(::box) }?.let(::add)
        }

        override suspend fun addCallers(id: String) {
            addCallers(pointers[id] ?: return)
            countImplementations()
        }

        override suspend fun addCallees(id: String) {
            addOutgoing(pointers[id] ?: return)
            countImplementations()
        }

        override suspend fun addImplementations(id: String) {
            val pointer = pointers[id] ?: return
            val boxes = read { pointer.find()?.let { implementationsOf(it, scope).members.map(::box) } }.orEmpty()
            boxes.forEach { addImplementation(pointer.id, it) }
            update(id) { it.copy(implementationsShown = true) }
            countImplementations()
        }

        override suspend fun listCallers(id: String): List<Caller> {
            val pointer = pointers[id] ?: return emptyList()
            return callersOf(pointer)?.callers.orEmpty().map { (box, _) ->
                Caller(box.member!!.id, "${box.classes.first().name}.${box.member.signature}", box.file.path)
            }
        }

        override suspend fun addCaller(id: String, callerId: String) {
            callersOf(pointers[id] ?: return)?.callers.orEmpty().filter { it.first.member!!.id == callerId }.forEach(::addCaller)
            countImplementations()
        }

        private inner class FlowPart(val pointer: Pointer, val label: String?, val test: Boolean) {
            @Volatile var box: Box? = null
            @Volatile var calls: List<MapEdge>? = null
        }

        /** Remembers a member the search came across. Needs a read action. */
        private fun partOf(member: CodeMember): FlowPart {
            return FlowPart(pointerTo(member), member.language.entryLabel(member), isTest(member))
        }

        private val source = object : CallSource {
            override suspend fun callers(id: String): Callers {
                val pointer = parts[id]?.pointer ?: return Callers(emptyList(), emptySet(), true)
                val found = search(pointer) ?: return Callers(emptyList(), emptySet(), true)
                read { found.callers.filter { it.id !in parts }.mapNotNull { it.find()?.let(::partOf) } }.forEach { parts.putIfAbsent(it.pointer.id, it) }
                return Callers(found.callers.map { it.id }, found.viaParent, found.complete)
            }

            override suspend fun prepareCallers(ids: List<String>) {
                val pointers = ids.mapNotNull { parts[it]?.pointer }
                searchTogether(pointers)
                pointers.lookUp { search(it) }
            }

            override suspend fun prepareCallees(ids: List<String>) {
                ids.filter { it in parts }.lookUp { callees(it) }
            }

            override suspend fun callees(id: String): List<Callee> {
                val part = parts[id] ?: return emptyList()
                val calls = part.calls ?: read {
                    val member = part.pointer.find() ?: return@read null
                    val called = outgoingFrom(member).edges.mapNotNull { edge ->
                        (edge.target as? Target.Member)?.let { it.member to edge.from(id, it.id, edge.certainty) }
                    }
                    val implementing = implementationsOf(member, scope).members
                        .map { it to MapEdge(id, it.id, EdgeKind.CALLS, Certainty.POSSIBLE) }
                    Triple(box(member), (called + implementing).map { it.second }, (called + implementing).map { partOf(it.first) })
                }?.let { (box, edges, new) ->
                    new.forEach { parts.putIfAbsent(it.pointer.id, it) }
                    part.box = box
                    edges
                }.orEmpty().also { part.calls = it }
                return calls.map { Callee(it.to, it.context, it.certainty == Certainty.POSSIBLE) }
            }

            override fun entryLabel(id: String) = parts[id]?.label
            override fun isTest(id: String) = parts[id]?.test == true
            override fun isMethod(id: String) = parts[id]?.pointer?.kind == MemberKind.METHOD
        }

        override suspend fun findFlows() {
            val roots = if (start != null) listOf(start)
            else labels.members.values.filter { it.status != Status.DELETED && !labels.files.getValue(labels.classes.getValue(it.classId).fileId).test }.map { it.id }
            parts.clear()
            for (id in roots) {
                val pointer = pointers[id] ?: continue
                read { pointer.find()?.let(::partOf) }?.let { parts[id] = it }
            }
            val found = FlowFinder(source, roots.filter { it in parts }, members.keys.toSet(), MAX_FLOW_MEMBERS).find()
            for (id in found.untested) update(id) { it.copy(attention = attentionOf(it.attention?.reasons.orEmpty() + UNTESTED)) }
            reachedBy.clear()
            flows = found.flows.map { flow ->
                val id = "flow:${flow.start}"
                reachedBy[id] = flow.reached
                val first = parts.getValue(flow.start).box
                val label = flow.label ?: "${first?.classes?.first()?.name}.${first?.member?.name()}()"
                val steps = flow.steps.map { members[it] ?: parts[it]?.box?.member }
                MapFlow(
                    id, label, flow.steps, flow.conditions, flow.notFollowed, steps.count { it?.attention != null },
                    hashOf(flow.steps + steps.map { it?.contentHash.orEmpty() }),
                )
            }.sortedByDescending { it.lookHard }
            flowsComplete = found.complete
        }

        private fun MapMember.name() = signature.substringBefore('(')

        override suspend fun showFlow(id: String) {
            val reached = reachedBy[id] ?: return
            for (part in reached.mapNotNull { parts[it] }) {
                part.box?.let(::add)
                part.calls.orEmpty().filter { it.to in reached }.forEach(::add)
            }
            countImplementations()
        }

        override suspend fun sourceOf(id: String): Source? {
            val shown = members[id] ?: return null
            val path = classes[shown.classId]?.fileId ?: return null
            val pointer = pointers[id]
            return read {
                val working = pointer?.find()
                fun classesInText(text: String) = languageFor(path)?.let { it.classesIn(it.parse(text, root, path)) }
                val member = labels.texts[path]?.let(::classesInText)?.flatMap { it.members }?.firstOrNull { it.id == id } ?: working
                if (member == null || member.hash != shown.contentHash) return@read null
                // Only the working files can be resolved, so what a staged version calls comes from there.
                val calls = working?.let { outgoingFrom(it) }?.edges.orEmpty().mapNotNull { edge ->
                    val called = (edge.target as? Target.Member)?.member ?: return@mapNotNull null
                    val box = box(called)
                    Caller(called.id, "${box.classes.first().name}.${called.signature}" + called.returns?.let { ": $it" }.orEmpty(), box.file.path)
                }
                Source(path, member.hash, member.code, calls.distinctBy { it.id }, languageFor(path)?.name.orEmpty())
            }
        }

        override suspend fun locate(id: String): Location? = read {
            val element = pointers[id]?.find()?.elements?.first()
                ?: classes[id]?.let { cls -> classesOf(root, cls.fileId).firstOrNull { it.id == id }?.declaration }
            if (element == null) files[id]?.let { root.findFileByRelativePath(it.path) }?.let { Location(it, 0) }
            else element.containingFile.virtualFile?.let { Location(it, element.textOffset) }
        }

        /** Adds what each member calls and what calls it. */
        suspend fun addAround(changed: List<Pointer>) {
            searchTogether(changed)
            val found = changed.lookUp { pointer -> outgoingOf(pointer) to callersOf(pointer) }
            changed.zip(found).forEach { (pointer, around) ->
                addOutgoing(pointer, around.first)
                addCallers(pointer, around.second)
            }
        }

        /** Adds what a member calls and returns the members it reaches. */
        suspend fun addOutgoing(from: Pointer): List<Pointer> = addOutgoing(from, outgoingOf(from))

        private suspend fun outgoingOf(from: Pointer): Pair<Outgoing, List<Box>>? = read {
            val outgoing = outgoingFrom(from.find() ?: return@read null)
            outgoing to outgoing.edges.map { box(it.target) }
        }

        private fun addOutgoing(from: Pointer, found: Pair<Outgoing, List<Box>>?): List<Pointer> {
            pointers.putIfAbsent(from.id, from)
            val (outgoing, boxes) = found ?: return emptyList()
            boxes.forEach(::add)
            outgoing.edges.forEach { add(it.from(from.id, it.target.id, it.certainty)) }
            unresolved += outgoing.unresolved
            update(from.id) { it.copy(libraryCalls = outgoing.libraryCalls, calleesShown = true) }
            return boxes.mapNotNull { it.pointer }.distinctBy { it.id }
        }

        /** Adds one step of callers. Above [MAX_SHOWN_CALLERS] they are only counted. */
        suspend fun addCallers(to: Pointer) = addCallers(to, callersOf(to))

        private fun addCallers(to: Pointer, found: CallersFound?) {
            pointers.putIfAbsent(to.id, to)
            val callers = found?.callers ?: return
            val show = callers.size <= MAX_SHOWN_CALLERS
            update(to.id) { it.copy(callerCount = callers.size, callersComplete = found.complete, callersShown = show) }
            if (show) callers.forEach(::addCaller)
        }

        private fun addCaller(caller: Pair<Box, List<MapEdge>>) {
            add(caller.first)
            caller.second.forEach(::add)
        }

        private inner class CallersFound(val callers: List<Pair<Box, List<MapEdge>>>, val complete: Boolean)

        private suspend fun search(to: Pointer): Found? = searched[to.id] ?: read {
            val search = to.language.findCallers(to.find() ?: return@read null, scope, MAX_CALLER_REFERENCES, ::inProject)
            Found(search.callers.map(::pointerTo), search.viaParent, search.complete)
        }?.also { searched[to.id] = it }

        /** Fills in [searched] for methods that share their name with others. The rest are searched when they are needed. */
        private suspend fun searchTogether(pointers: List<Pointer>) {
            val byName = pointers.filter { it.kind == MemberKind.METHOD && it.id !in searched }
                .groupBy { it.language to it.id.substringAfter('#').substringBefore('(') }
            byName.entries.filter { it.value.size > 1 }.lookUp { (key, group) ->
                read {
                    val members = group.mapNotNull { pointer -> pointer.find()?.let { pointer.id to it } }
                    val searches = key.first.findCallersTogether(members.map { it.second }, project, scope, MAX_CALLER_REFERENCES, ::inProject)
                    members.map { it.first }.zip(searches.orEmpty()).map { (id, search) ->
                        id to Found(search.callers.map(::pointerTo), search.viaParent, search.complete)
                    }
                }.forEach { (id, found) -> searched[id] = found }
            }
        }

        private suspend fun callersOf(to: Pointer): CallersFound? {
            val found = search(to) ?: return null
            val callers = found.callers.filter { it.id != to.id }.mapNotNull { caller ->
                read {
                    val member = caller.find() ?: return@read null
                    val outgoing = outgoingFrom(member).edges
                    val exact = outgoing.filter { it.target.id == to.id }.map { it.from(caller.id, to.id, it.certainty) }
                    val possible = outgoing.filter { it.target.id in found.viaParent }
                        .map { it.from(caller.id, to.id, Certainty.POSSIBLE) }
                    (exact.ifEmpty { possible }).takeIf { it.isNotEmpty() }?.let { box(member) to it }
                }
            }
            return CallersFound(callers, found.complete)
        }

        /** Counts what implements each method on the map. A single implementation gets a possible arrow. */
        suspend fun countImplementations() {
            val open = pointers.values.filter { it.id !in counted }
            val found = open.lookUp { pointer ->
                read {
                    val found = implementationsOf(pointer.find() ?: return@read null, scope)
                    found.count to if (found.count == 1) found.members.singleOrNull()?.let(::box) else null
                }
            }
            for ((pointer, result) in open.zip(found)) {
                val (count, box) = result ?: continue
                counted += pointer.id
                update(pointer.id) { it.copy(implementationCount = count) }
                if (box != null) addImplementation(pointer.id, box)
            }
        }

        private fun addImplementation(of: String, box: Box) {
            add(box)
            add(MapEdge(of, box.member!!.id, EdgeKind.CALLS, Certainty.POSSIBLE))
        }

        private fun update(id: String, change: (MapMember) -> MapMember) {
            members.computeIfPresent(id) { _, member -> change(member) }
        }

        private fun add(edge: MapEdge) {
            val key = Triple(edge.from, edge.to, edge.kind)
            if (edges[key]?.certainty != Certainty.EXACT) edges[key] = edge
        }

        private fun add(box: Box) {
            files.putIfAbsent(box.file.id, box.file)
            box.classes.forEach { classes.putIfAbsent(it.id, it) }
            box.member?.let { members.putIfAbsent(it.id, it) }
            box.pointer?.let { pointers.putIfAbsent(it.id, it) }
        }

        private fun OutgoingEdge.from(from: String, to: String, certainty: Certainty) =
            MapEdge(from, to, kind, certainty, order, context, callSites)

        private fun box(target: Target): Box = when (target) {
            is Target.Member -> box(target.member)
            is Target.Type -> box(target.cls, null, null)
        }

        private fun box(member: CodeMember): Box {
            val label = labels.members[member.id]
                ?: MapMember(
                    member.id, member.classId, member.kind, member.signature, Status.EXISTING, contentHash = member.hash, returns = member.returns,
                    attention = attentionOf(if (isTest(member)) emptyList() else member.language.reasonsInCode(member)),
                )
            return box(member.owner, label, pointerTo(member))
        }

        private fun isTest(member: CodeMember) = member.elements.first().containingFile.virtualFile
            ?.let { ProjectFileIndex.getInstance(project).isInTestSourceContent(it) || languageFor(it.path)?.isTest(it.path) == true } == true

        private fun box(cls: CodeClass, member: MapMember?, pointer: Pointer?): Box {
            val psiFile = cls.declaration.containingFile
            val virtualFile = psiFile.virtualFile
            val path = VfsUtilCore.getRelativePath(virtualFile, root) ?: virtualFile.path
            val file = labels.files[path] ?: placeOf(root, path).let { place ->
                val language = languageOf(psiFile)
                MapFile(
                    path, path = path, status = Status.EXISTING, test = place.test,
                    packageName = language?.packageOf(psiFile).orEmpty(), module = place.module, layer = language?.layerOf(psiFile),
                )
            }
            val chain = generateSequence(cls) { it.parent }.map { labels.classes[it.id] ?: MapClass(it.id, path, it.parent?.id, it.name, it.kind, abstract = it.kind == ClassKind.CLASS && it.isAbstract) }
            return Box(file, chain.toList(), member, pointer)
        }
    }
}
