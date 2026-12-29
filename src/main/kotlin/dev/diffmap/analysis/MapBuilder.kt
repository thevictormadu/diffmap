package dev.diffmap.analysis

import com.intellij.openapi.diagnostic.logger
import com.intellij.openapi.project.Project
import com.intellij.openapi.vfs.LocalFileSystem
import com.intellij.openapi.vfs.VfsUtil
import com.intellij.openapi.vfs.VirtualFile
import com.intellij.psi.PsiFile
import dev.diffmap.attention.UNTESTED
import dev.diffmap.attention.attentionOf
import dev.diffmap.changes.ChangeSet
import dev.diffmap.changes.ChangesException
import dev.diffmap.changes.FileChange
import dev.diffmap.changes.Version
import dev.diffmap.flow.CallSource
import dev.diffmap.flow.Callee
import dev.diffmap.flow.Callers
import dev.diffmap.flow.FlowFinder
import dev.diffmap.lookUp
import dev.diffmap.model.CallSite
import dev.diffmap.model.Certainty
import dev.diffmap.model.EdgeKind
import dev.diffmap.model.MapClass
import dev.diffmap.model.MapEdge
import dev.diffmap.model.MapFile
import dev.diffmap.model.MapFlow
import dev.diffmap.model.MapMember
import dev.diffmap.model.MapModel
import dev.diffmap.model.MemberKind
import dev.diffmap.model.Status
import dev.diffmap.model.UnresolvedCall
import dev.diffmap.walk.CallTo
import dev.diffmap.walk.Called
import dev.diffmap.walk.Inside
import dev.diffmap.walk.Runs
import dev.diffmap.walk.Stop
import dev.diffmap.walk.Walk
import dev.diffmap.walk.WalkSource
import java.util.concurrent.ConcurrentHashMap
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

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
 * Builds the map from the changes and what each [CodeSource] says about the code. One map can hold several languages.
 * Nothing here reads code itself, except to compare versions.
 */
class MapBuilder(private val project: Project) {
    private val code = IdeCode(project)

    /** Whether a file can be on the map. */
    fun handles(path: String): Boolean = canMap(path)

    /** The changed members, what they call and what calls them. */
    suspend fun mapChanges(changes: ChangeSet): DiffMap {
        val times = Times()
        val labels = compare(changes)
        times.done("compared")
        val sources = Sources(changes.root, labels)
        val map = GrowingMap(changes.root, sources, labels, changes.otherFiles)
        map.addChanges()
        map.addAround(sources.locate(labels.members.values.filter { it.status != Status.DELETED }))
        times.done("calls and callers")
        map.countImplementations()
        times.done("implementations")
        LOG.info("Analysed ${changes.files.size} files: $times")
        return map
    }

    /** What a map should start from when the caret is at [offset]. */
    suspend fun startAt(file: VirtualFile, offset: Int): CaretStart = remoteLanguageFor(file.path)?.startAt(project, file, offset) ?: code.read {
        val element = code.elementAt(file, offset) ?: return@read CaretStart.Nothing
        val member = enclosingMember(element)
        if (member != null && member.kind != MemberKind.FIELD) return@read CaretStart.Member(member.id)
        val cls = languageOf(element)?.enclosingClass(element) ?: return@read CaretStart.Nothing
        val methods = cls.members.filter { it.kind != MemberKind.FIELD }
        if (methods.isEmpty()) CaretStart.Nothing
        else CaretStart.Choose(methods.map { CaretStart.Option(it.id, it.signature, it.elements.first().textRange.startOffset) })
    }

    /** The method at [offset], one step of callers and two of callees. [uncommitted] supplies the change labels. */
    suspend fun mapFromCaret(file: VirtualFile, offset: Int, uncommitted: ChangeSet): DiffMap {
        val start = handleAt(file, offset) ?: throw IllegalArgumentException("There is no method at the caret.")
        val labels = compare(uncommitted, blame = false)
        val map = GrowingMap(uncommitted.root, Sources(uncommitted.root, labels), labels, 0, start.id)
        map.addMember(start)
        map.addCallers(start)
        // A property only reads or sets its field, so there is nothing further to follow.
        map.addOutgoing(start).filter { it.id != start.id && it.expandable }.forEach { map.addOutgoing(it) }
        map.countImplementations()
        return map
    }

    private suspend fun handleAt(file: VirtualFile, offset: Int): Handle? {
        val remote = remoteLanguageFor(file.path)
            ?: return code.read { code.elementAt(file, offset)?.let(::enclosingMember)?.let(code::pointerTo) }
        val id = (remote.startAt(project, file, offset) as? CaretStart.Member)?.id ?: return null
        return remote.members(project, listOf(id)).single()?.member?.let { RemoteHandle(it.id, it.kind, remote) }
    }

    /** Who to ask about each part of one map. */
    private inner class Sources(root: VirtualFile, private val labels: Labels) {
        private val ide = IdeSource(project, code, root, labels)
        private val remote = REMOTE_LANGUAGES.extensionList.associateWith { RemoteSource(project, it, root, labels) }

        fun of(handle: Handle): CodeSource = if (handle is RemoteHandle) remote.getValue(handle.language) else ide
        fun of(path: String): CodeSource = remoteLanguageFor(path)?.let(remote::get) ?: ide

        /** Finds changed members in the working files, where their calls are resolved. */
        suspend fun locate(members: List<MapMember>): List<Handle> =
            members.mapNotNull { member -> labels.classes[member.classId]?.fileId?.let { member to it } }
                .groupBy { of(it.second) }.flatMap { (source, its) -> source.handlesOf(its) }

        suspend fun prepare(handles: List<Handle>, ask: suspend CodeSource.(List<Handle>) -> Unit) =
            handles.groupBy(::of).forEach { (source, its) -> source.ask(its) }
    }

    // What changed

    private class Compared(val file: MapFile, val classes: List<MapClass>, val members: List<MapMember>)

    /** Without [blame], the rules that look at the change itself are left out. */
    private suspend fun compare(changes: ChangeSet, blame: Boolean = true): Labels {
        val files = LinkedHashMap<String, MapFile>()
        val classes = LinkedHashMap<String, MapClass>()
        val members = LinkedHashMap<String, MapMember>()
        readAgain(changes)
        val (ide, remote) = changes.files.flatMap(::oneProgramEach).partition { remoteOf(it) == null }
        val all = ide.lookUp { change -> code.read { compareInIde(changes.root, change, blame) } } +
            remote.groupBy { remoteOf(it)!! }.flatMap { (language, its) -> compareRemotely(changes.root, language, its, blame) }
        for (compared in all) {
            files[compared.file.id] = compared.file
            compared.classes.forEach { classes[it.id] = it }
            compared.members.forEach { members[it.id] = it }
        }
        val texts = changes.files.mapNotNull { change -> (change.new as? Version.Text)?.let { change.newPath to it.text } }
        return Labels(files, classes, members, texts.toMap())
    }

    private fun remoteOf(change: FileChange) = remoteLanguageFor(change.newPath)

    /** A file that moved between code the IDE reads and code another program reads is one deleted file and one new one. */
    private fun oneProgramEach(change: FileChange): List<FileChange> =
        if (change.old == null || change.new == null || !canMap(change.oldPath) || remoteLanguageFor(change.oldPath) === remoteOf(change)) listOf(change)
        else listOf(change.copy(newPath = change.oldPath, new = null), change.copy(oldPath = change.newPath, old = null))

    private fun statusOf(change: FileChange) = when {
        change.old == null -> Status.NEW
        change.new == null -> Status.DELETED
        else -> Status.CHANGED
    }

    /** Needs a read action. */
    private fun compareInIde(root: VirtualFile, change: FileChange, blame: Boolean): Compared {
        val path = change.newPath
        val language = languageFor(path)
        val oldLanguage = languageFor(change.oldPath) ?: language
        val old = change.old?.let { version -> oldLanguage?.let { code.parse(it, version.text, root, change.oldPath) } }
        val new = when (val version = change.new) {
            null -> null
            is Version.Text -> language?.let { code.parse(it, version.text, root, path) }
            Version.Working -> code.workingFile(root, path)
        }
        fun classes(file: PsiFile?, of: LanguageAnalyzer?) = file?.let { of?.classesIn(it) }.orEmpty()
        val place = code.placeOf(root, path)
        val (file, itsLanguage) = if (new != null) new to language else old to oldLanguage
        val comparison = compare(classes(old, oldLanguage), classes(new, language), language.takeIf { it === oldLanguage })
        // What was deleted is on the map too, so then the file holds more than its one class.
        val onlyClass = file?.let { itsLanguage?.let { of -> onlyClassIn(it, path, of) } }?.takeIf { id -> comparison.classes.singleOrNull()?.id == id }
        return compared(
            MapFile(
                path, path = path, status = statusOf(change), alsoUnstaged = change.alsoUnstaged, test = place.test,
                packageName = file?.let { itsLanguage?.packageOf(it) }.orEmpty(), module = place.module,
                layer = file?.let { itsLanguage?.layerOf(it) }, onlyClass = onlyClass,
                classNames = file?.let { itsLanguage?.let { of -> classNamesIn(it, of) } }.orEmpty(),
            ),
            comparison, blame,
        ) { it.language.reasonsInCode(it) }
    }

    /** Asks for every version of every file at once. */
    private suspend fun compareRemotely(root: VirtualFile, language: RemoteLanguage, changes: List<FileChange>, blame: Boolean): List<Compared> {
        val old = changes.map { change -> change.old?.let { RemoteVersion(absolute(root, change.oldPath), it.text) } }
        val new = changes.map { change -> change.new?.let { RemoteVersion(absolute(root, change.newPath), (it as? Version.Text)?.text) } }
        val asked = (old + new).filterNotNull()
        val files = language.read(project, asked)
        check(files.size == asked.size) { "Asked for ${asked.size} files and got ${files.size}." }
        val found = asked.zip(files).toMap()
        // Without this, everything in the file would look deleted.
        asked.firstOrNull { found[it] == null }?.let { throw ChangesException("${language.name} code could not be read: ${it.path.substringAfterLast('/')}") }
        return changes.indices.map { i ->
            val before = old[i]?.let(found::get)
            val after = new[i]?.let(found::get)
            val file = after ?: before ?: RemoteFile(changes[i].newPath)
            compared(
                file.toMapFile(changes[i].newPath, statusOf(changes[i]), changes[i].alsoUnstaged),
                compare(before?.classes.orEmpty(), after?.classes.orEmpty(), language), blame,
            ) { it.reasons }
        }
    }

    private fun <M : MemberVersion> compared(file: MapFile, comparison: Comparison<M>, blame: Boolean, reasonsInCode: (M) -> List<String>) = Compared(
        file,
        comparison.classes.map { cls ->
            val reasons = if (blame && !file.test) cls.reasons else emptyList()
            MapClass(cls.id, file.id, cls.parentId, cls.name, cls.kind, cls.status, attentionOf(reasons), cls.hash, cls.abstract)
        },
        comparison.members.map { (member, classId, status, renamedFrom, reasons) ->
            MapMember(
                member.id, classId, member.kind, member.signature, status, contentHash = member.hash, renamedFrom = renamedFrom,
                returns = member.returns,
                attention = if (file.test) null else attentionOf(
                    (if (blame) reasons else emptyList()) + if (status == Status.DELETED) emptyList() else reasonsInCode(member),
                ),
            )
        },
    )

    /** Files written outside the IDE may be unknown to it, or known with their old text. */
    private suspend fun readAgain(changes: ChangeSet) = withContext(Dispatchers.IO) {
        val folder = changes.root.toNioPath()
        val files = changes.files.filter { it.new != null }
            .mapNotNull { LocalFileSystem.getInstance().refreshAndFindFileByNioFile(folder.resolve(it.newPath)) }
        VfsUtil.markDirtyAndRefresh(false, false, false, *files.toTypedArray())
    }

    // Collecting the map

    private inner class GrowingMap(
        private val root: VirtualFile,
        private val sources: Sources,
        private val labels: Labels,
        private val otherChangedFiles: Int,
        private val start: String? = null,
    ) : DiffMap {
        private val files = LinkedHashMap<String, MapFile>()
        private val classes = LinkedHashMap<String, MapClass>()
        private val members = LinkedHashMap<String, MapMember>()
        private val handles = LinkedHashMap<String, Handle>()
        private val edges = LinkedHashMap<Triple<String, String, EdgeKind>, MapEdge>()
        private val unresolved = LinkedHashSet<UnresolvedCall>()
        private val counted = mutableSetOf<String>()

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

        suspend fun addMember(handle: Handle) {
            sources.of(handle).box(handle)?.let(::add)
        }

        /** Something is asked for at a method that only a walk brought here. From now on it belongs to the map. */
        private fun keep(id: String): Handle? {
            if (id !in handles) walkedBoxes[id]?.let(::add)
            return handles[id]
        }

        override suspend fun addCallers(id: String) {
            addCallers(keep(id) ?: return)
            countImplementations()
        }

        override suspend fun addCallees(id: String) {
            addOutgoing(keep(id) ?: return)
            countImplementations()
        }

        override suspend fun addImplementations(id: String) {
            val handle = keep(id) ?: return
            sources.of(handle).implementations(handle, onlySingle = false)?.boxes.orEmpty().forEach { addImplementation(id, it) }
            update(id) { it.copy(implementationsShown = true) }
            countImplementations()
        }

        override suspend fun listCallers(id: String): List<Caller> =
            handleOf(id)?.let { callersOf(it) }?.callers.orEmpty().map { (box, _) -> callerOf(box) }

        override suspend fun addCaller(id: String, callerId: String) {
            callersOf(keep(id) ?: return)?.callers.orEmpty().filter { it.first.member!!.id == callerId }.forEach(::addCaller)
            countImplementations()
        }

        private inner class FlowPart(val step: Step) {
            @Volatile var box: Box? = null
            @Volatile var calls: List<MapEdge>? = null
        }

        /** Remembers a member the search came across. */
        private fun remember(step: Step) = parts.putIfAbsent(step.handle.id, FlowPart(step))

        private val source = object : CallSource {
            override suspend fun callers(id: String): Callers {
                val handle = parts[id]?.step?.handle ?: return Callers(emptyList(), emptySet(), true)
                val source = sources.of(handle)
                val found = source.search(handle) ?: return Callers(emptyList(), emptySet(), true)
                source.steps(found.callers.filter { it.id !in parts }).forEach(::remember)
                return Callers(found.callers.map { it.id }, found.viaParent, found.complete)
            }

            override suspend fun prepareCallers(ids: List<String>) {
                val handles = ids.mapNotNull { parts[it]?.step?.handle }
                sources.prepare(handles) { prepareSearch(it) }
                handles.lookUp { sources.of(it).search(it) }
            }

            override suspend fun prepareCallees(ids: List<String>) {
                val handles = ids.mapNotNull { id -> parts[id]?.takeIf { it.calls == null }?.step?.handle }
                sources.prepare(handles) { prepareCalls(it) }
                sources.prepare(handles) { prepareImplementations(it) }
                ids.filter { it in parts }.lookUp { callees(it) }
            }

            override suspend fun callees(id: String): List<Callee> {
                val part = parts[id] ?: return emptyList()
                val calls = part.calls ?: sources.of(part.step.handle).follow(part.step.handle)?.let { followed ->
                    followed.calls.forEach { remember(it.first) }
                    part.box = followed.box
                    followed.calls.map { it.second }
                }.orEmpty().also { part.calls = it }
                return calls.map { Callee(it.to, it.context, it.certainty == Certainty.POSSIBLE) }
            }

            override fun entryLabel(id: String) = parts[id]?.step?.label
            override fun isTest(id: String) = parts[id]?.step?.test == true
            override fun isMethod(id: String) = parts[id]?.step?.handle?.kind == MemberKind.METHOD
        }

        override suspend fun findFlows(canTrust: () -> Boolean) {
            val roots = if (start != null) listOf(start)
            else labels.members.values.filter { it.status != Status.DELETED && !labels.files.getValue(labels.classes.getValue(it.classId).fileId).test }.map { it.id }
            parts.clear()
            for (handle in roots.mapNotNull { handles[it] }) sources.of(handle).steps(listOf(handle)).forEach { parts[handle.id] = FlowPart(it) }
            val found = FlowFinder(source, roots.filter { it in parts }, members.keys.toSet(), MAX_FLOW_MEMBERS).find()
            if (canTrust()) for (id in found.untested) update(id) { it.copy(attention = attentionOf(it.attention?.reasons.orEmpty() + UNTESTED)) }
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

        // Walking

        /** What a walk came across. */
        private val walked = mutableMapOf<String, Handle>()
        private val walkedBoxes: MutableMap<String, Box> = ConcurrentHashMap()
        /** Kept for one walk, whose every stop asks for the calls of its caller again. */
        private val walkedCalls = mutableMapOf<String, Calls>()
        private suspend fun walkedCallsOf(from: Handle) = walkedCalls[from.id] ?: sources.of(from).calls(from)?.also { walkedCalls[from.id] = it }
        private fun handleOf(id: String) = handles[id] ?: walked[id] ?: parts[id]?.step?.handle

        override suspend fun walkFrom(id: String, stopsAt: (MemberKind) -> Boolean, within: ((String) -> Boolean)?): Walk? {
            val start = handleOf(id) ?: return null
            walkedCalls.clear()
            val inTest = sources.of(start).box(start)?.file?.test == true
            return Walk.from(id, WalkedCode(inTest), stopsAt, within)
        }

        override suspend fun walkedTo(stop: Stop): Walked {
            suspend fun boxOf(id: String) = handleOf(id)?.let { sources.of(it).box(it) }
            val boxes = mutableListOf<Box>()
            val arrows = mutableListOf<MapEdge>()
            val from = stop.path.getOrNull(stop.path.size - 2)
            if (from != null) {
                val called = stop.through ?: stop.id
                handleOf(from)?.let { walkedCallsOf(it) }?.calls.orEmpty().filter { it.box.handle?.id == called }.forEach {
                    boxes += it.box
                    arrows += it.edge(from)
                }
                if (stop.through != null) arrows += implementedBy(stop.through, stop.id)
            }
            boxOf(stop.id)?.let { boxes += it }
            boxes.forEach { box -> box.member?.let { walkedBoxes.putIfAbsent(it.id, box) } }
            return Walked(
                boxes.map { it.file }, boxes.flatMap { it.classes }, boxes.mapNotNull { it.member }, arrows, arrows.map { it.from to it.to }.toSet(),
                stop.choice?.options.orEmpty().associateWith { id -> boxOf(id)?.takeIf { it.member != null }?.let { callerOf(it).label } ?: id },
            )
        }

        private inner class WalkedCode(private val inTest: Boolean) : WalkSource {
            override suspend fun callsIn(id: String): Inside? {
                val handle = handleOf(id) ?: return null
                val found = walkedCallsOf(handle) ?: return null
                val places = found.calls.filter { it.isCall() }
                    .flatMap { call -> call.callSites.ifEmpty { listOf(CallSite(0)) }.map { site -> (site.order.takeIf { it > 0 } ?: call.order) to (call to site) } }
                    .groupBy({ it.first }, { it.second }).toSortedMap().values
                val calls = places.mapNotNull { place ->
                    val targets = place.mapNotNull { (call) -> call.box.handle?.let { walked.putIfAbsent(it.id, it); Called(it.id, it.kind) } }
                    if (targets.isEmpty()) null else place.first().second.let { CallTo(targets, it.line, it.context) }
                }
                return Inside(calls, places.size - calls.size, found.libraryCalls.size, found.unresolved.size)
            }

            /** Reading a property can run code too. Reading a field cannot. */
            private fun Call.isCall() = kind != EdgeKind.READS && kind != EdgeKind.WRITES || box.member?.kind == MemberKind.PROPERTY

            override suspend fun runs(id: String): Runs {
                val handle = handleOf(id) ?: return Runs(hasBody = true, emptyList(), 0, 0)
                val source = sources.of(handle)
                val found = source.implementations(handle, onlySingle = false)
                val boxes = found?.boxes.orEmpty()
                boxes.forEach { box -> box.handle?.let { walked.putIfAbsent(it.id, it) } }
                val (tests, others) = boxes.filter { box -> box.handle?.let { sources.of(it).hasBody(it) } == true }.partition { it.file.test && !inTest }
                return Runs(source.hasBody(handle), others.map { it.handle!!.id }.sorted(), tests.size, (found?.count ?: 0) - boxes.size)
            }
        }

        override suspend fun sourceOf(id: String): Source? {
            val shown = members[id] ?: walkedBoxes[id]?.member ?: return null
            val path = classes[shown.classId]?.fileId ?: walkedBoxes[id]?.file?.id ?: return null
            return sources.of(path).sourceOf(shown, path, handleOf(id))
        }

        override suspend fun locate(id: String): Location? = handleOf(id)?.let { sources.of(it).locate(it) }
            ?: (classes[id] ?: walkedBoxes.values.firstNotNullOfOrNull { box -> box.classes.firstOrNull { it.id == id } })?.let { sources.of(it.fileId).locate(it) }
            ?: files[id]?.let { file -> code.read { root.findFileByRelativePath(file.path) } }?.let { Location(it, 0) }

        /** Adds what each member calls and what calls it. */
        suspend fun addAround(changed: List<Handle>) {
            sources.prepare(changed) { prepareCalls(it) }
            sources.prepare(changed) { prepareSearch(it) }
            val found = changed.lookUp { handle -> sources.of(handle).calls(handle) to callersOf(handle) }
            changed.zip(found).forEach { (handle, around) ->
                addOutgoing(handle, around.first)
                addCallers(handle, around.second)
            }
        }

        /** Adds what a member calls and returns the members it reaches. */
        suspend fun addOutgoing(from: Handle): List<Handle> = addOutgoing(from, sources.of(from).calls(from))

        private fun addOutgoing(from: Handle, found: Calls?): List<Handle> {
            handles.putIfAbsent(from.id, from)
            if (found == null) return emptyList()
            found.calls.forEach { add(it.box) }
            found.calls.forEach { add(it.edge(from.id)) }
            unresolved += found.unresolved
            update(from.id) { it.copy(libraryCalls = found.libraryCalls, calleesShown = true) }
            return found.calls.mapNotNull { it.box.handle }.distinctBy { it.id }
        }

        /** Adds one step of callers. Above [MAX_SHOWN_CALLERS] they are only counted. */
        suspend fun addCallers(to: Handle) = addCallers(to, callersOf(to))

        private fun addCallers(to: Handle, found: CallersFound?) {
            handles.putIfAbsent(to.id, to)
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

        private suspend fun callersOf(to: Handle): CallersFound? {
            val source = sources.of(to)
            val found = source.search(to) ?: return null
            return CallersFound(source.calling(to, found), found.complete)
        }

        /** Counts what implements each method on the map. A single implementation gets a possible arrow. */
        suspend fun countImplementations() {
            val open = handles.values.filter { it.id !in counted }
            sources.prepare(open) { prepareImplementations(it) }
            val found = open.lookUp { sources.of(it).implementations(it, onlySingle = true) }
            for ((handle, result) in open.zip(found)) {
                if (result == null) continue
                counted += handle.id
                update(handle.id) { it.copy(implementationCount = result.count) }
                result.boxes.singleOrNull()?.let { addImplementation(handle.id, it) }
            }
        }

        private fun addImplementation(of: String, box: Box) {
            add(box)
            add(implementedBy(of, box.member!!.id))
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
            box.handle?.let { handles.putIfAbsent(it.id, it) }
        }
    }
}
