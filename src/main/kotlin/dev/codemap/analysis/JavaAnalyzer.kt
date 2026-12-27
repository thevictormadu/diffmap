package dev.codemap.analysis

import com.intellij.lang.java.JavaLanguage
import com.intellij.openapi.application.ReadConstraint
import com.intellij.openapi.application.constrainedReadAction
import com.intellij.openapi.project.Project
import com.intellij.openapi.roots.ProjectFileIndex
import com.intellij.openapi.vfs.LocalFileSystem
import com.intellij.openapi.vfs.VfsUtilCore
import com.intellij.openapi.vfs.VirtualFile
import com.intellij.psi.PsiClass
import com.intellij.psi.PsiElement
import com.intellij.psi.PsiFileFactory
import com.intellij.psi.PsiJavaFile
import com.intellij.psi.PsiManager
import com.intellij.psi.PsiMember
import com.intellij.psi.SmartPointerManager
import com.intellij.psi.SmartPsiElementPointer
import com.intellij.psi.search.GlobalSearchScope
import com.intellij.psi.util.PsiTreeUtil
import dev.codemap.changes.ChangeSet
import dev.codemap.changes.Version
import dev.codemap.model.Certainty
import dev.codemap.model.EdgeKind
import dev.codemap.model.MapClass
import dev.codemap.model.MapEdge
import dev.codemap.model.MapFile
import dev.codemap.model.MapMember
import dev.codemap.model.MapModel
import dev.codemap.model.MemberKind
import dev.codemap.model.Status
import dev.codemap.model.UnresolvedCall
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/**
 * Builds the map from IntelliJ's own Java model.
 *
 * Work is split into many short read actions, so typing is never blocked and a cancelled map stops quickly.
 * A read action may run again from the start, so each one only returns plain data and pointers.
 */
class JavaAnalyzer(private val project: Project) : LanguageAnalyzer {
    override fun handles(path: String) = path.endsWith(".java")

    override suspend fun mapChanges(changes: ChangeSet): CodeMap {
        val labels = compare(changes)
        val map = JavaCodeMap(changes.root, labels, changes.otherFiles)
        map.addChanges()
        for (member in labels.members.values.filter { it.status != Status.DELETED }) {
            val pointer = locate(changes.root, labels, member) ?: continue
            map.addOutgoing(pointer)
            map.addCallers(pointer)
        }
        map.countImplementations()
        return map
    }

    override suspend fun startAt(file: VirtualFile, offset: Int): CaretStart = read {
        val element = PsiManager.getInstance(project).findFile(file)?.findElementAt(offset) ?: return@read CaretStart.Nothing
        val member = enclosingMember(element)
        if (member != null && member.kind != MemberKind.FIELD) return@read CaretStart.Member(member.id)
        val cls = generateSequence(PsiTreeUtil.getParentOfType(element, PsiClass::class.java, false)) { it.containingClass }
            .firstOrNull { it.qualifiedName != null } ?: return@read CaretStart.Nothing
        val methods = membersOf(cls).filter { it.kind != MemberKind.FIELD }
        if (methods.isEmpty()) CaretStart.Nothing
        else CaretStart.Choose(methods.map { CaretStart.Option(it.id, it.signature, it.elements.first().textRange.startOffset) })
    }

    override suspend fun mapFromCaret(file: VirtualFile, offset: Int, uncommitted: ChangeSet): CodeMap {
        val start = read {
            PsiManager.getInstance(project).findFile(file)?.findElementAt(offset)?.let(::enclosingMember)?.let(::pointerTo)
        } ?: throw IllegalArgumentException("There is no method at the caret.")
        val map = JavaCodeMap(uncommitted.root, compare(uncommitted), 0, start.id)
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

    private class Labels(val files: Map<String, MapFile>, val classes: Map<String, MapClass>, val members: Map<String, MapMember>)

    private class Compared(val file: MapFile, val classes: List<ComparedClass>, val members: List<MapMember>)

    private suspend fun compare(changes: ChangeSet): Labels {
        val files = LinkedHashMap<String, MapFile>()
        val classes = LinkedHashMap<String, MapClass>()
        val members = LinkedHashMap<String, MapMember>()
        for (change in changes.files) {
            // Files written outside the IDE may not be known to it yet.
            if (change.new != null) withContext(Dispatchers.IO) {
                LocalFileSystem.getInstance().refreshAndFindFileByNioFile(changes.root.toNioPath().resolve(change.newPath))
            }
            val path = change.newPath
            val status = when {
                change.old == null -> Status.NEW
                change.new == null -> Status.DELETED
                else -> Status.CHANGED
            }
            val compared = read {
                val old = change.old?.let { parse(it.text) }
                val new = when (val version = change.new) {
                    null -> null
                    is Version.Text -> parse(version.text)
                    Version.Working -> javaFile(changes.root, path)
                }
                val comparison = compareJava(old, new)
                val place = placeOf(changes.root, path)
                Compared(
                    MapFile(
                        path, path = path, status = status, alsoUnstaged = change.alsoUnstaged, test = place.test,
                        packageName = (new ?: old)?.packageName.orEmpty(), module = place.module,
                    ),
                    comparison.classes, comparison.members.map { it.toMapMember() },
                )
            }
            files[path] = compared.file
            compared.classes.forEach { classes[it.id] = MapClass(it.id, path, it.parentId, it.name, it.kind, it.status) }
            compared.members.forEach { members[it.id] = it }
        }
        return Labels(files, classes, members)
    }

    private fun ComparedMember.toMapMember() = MapMember(
        member.id, member.classId, member.kind, member.signature, status, contentHash = member.hash, renamedFrom = renamedFrom,
    )

    private fun parse(text: String) =
        PsiFileFactory.getInstance(project).createFileFromText("Version.java", JavaLanguage.INSTANCE, text, false, false) as PsiJavaFile

    private fun javaFile(root: VirtualFile, path: String) =
        root.findFileByRelativePath(path)?.let { PsiManager.getInstance(project).findFile(it) } as? PsiJavaFile

    /** Finds a changed member in the working files, where its calls are resolved. */
    private suspend fun locate(root: VirtualFile, labels: Labels, member: MapMember): Pointer? = read {
        val path = labels.classes[member.classId]?.fileId ?: return@read null
        val cls = javaFile(root, path)?.let(::classesIn)?.firstOrNull { it.qualifiedName == member.classId }
        cls?.let(::membersOf)?.firstOrNull { it.id == member.id }?.let(::pointerTo)
    }

    // Looking things up again in each read action

    private class Pointer(val id: String, val kind: MemberKind, private val element: SmartPsiElementPointer<PsiElement>) {
        val expandable get() = kind == MemberKind.METHOD || kind == MemberKind.CONSTRUCTOR
        fun find(): JavaMember? = element.element?.let(::memberOf)
    }

    private fun pointerTo(member: JavaMember) =
        Pointer(member.id, member.kind, SmartPointerManager.createPointer(member.elements.first()))

    private fun inProject(element: PsiElement): Boolean {
        val owner = generateSequence(element) { (it as? PsiMember)?.containingClass }.last()
        val file = owner.containingFile?.virtualFile ?: return false
        return ProjectFileIndex.getInstance(project).isInSourceContent(file)
    }

    private class Place(val test: Boolean, val module: String)

    /** A deleted file is gone, but the folder it was in, or one above, still tells where it belonged. */
    private fun placeOf(root: VirtualFile, path: String): Place {
        val nearest = generateSequence(path) { it.substringBeforeLast('/', "").ifEmpty { null } }
            .firstNotNullOfOrNull { root.findFileByRelativePath(it) } ?: return Place(false, "")
        val index = ProjectFileIndex.getInstance(project)
        // Gradle imports the main and test code of one module as two.
        val module = index.getModuleForFile(nearest)?.name.orEmpty().removeSuffix(".main").removeSuffix(".test")
        return Place(index.isInTestSourceContent(nearest), module)
    }

    // Collecting the map

    /** A box with everything around it, as plain data. */
    private class Box(val file: MapFile, val classes: List<MapClass>, val member: MapMember?, val pointer: Pointer?)

    private inner class JavaCodeMap(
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

        override val model
            get() = MapModel(
                files = files.values.toList(),
                classes = classes.values.toList(),
                members = members.values.toList(),
                edges = edges.values.toList(),
                unresolved = unresolved.toList(),
                start = start,
                otherChangedFiles = otherChangedFiles,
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
            val boxes = read { pointer.find()?.let { findImplementations(it, scope, MAX_IMPLEMENTATIONS).members.map(::box) } }.orEmpty()
            boxes.forEach { addImplementation(pointer.id, it) }
            update(id) { it.copy(implementationsShown = true) }
            countImplementations()
        }

        override suspend fun listCallers(id: String): List<Caller> {
            val pointer = pointers[id] ?: return emptyList()
            return callersOf(pointer).orEmpty().map { (box, _) ->
                Caller(box.member!!.id, "${box.classes.first().name}.${box.member.signature}", box.file.path)
            }
        }

        override suspend fun addCaller(id: String, callerId: String) {
            callersOf(pointers[id] ?: return).orEmpty().filter { it.first.member!!.id == callerId }.forEach(::addCaller)
            countImplementations()
        }

        override suspend fun locate(id: String): Location? = read {
            val element = pointers[id]?.find()?.elements?.first()
                ?: classes[id]?.let { cls -> javaFile(root, cls.fileId)?.let(::classesIn)?.firstOrNull { it.qualifiedName == id } }
            if (element == null) files[id]?.let { root.findFileByRelativePath(it.path) }?.let { Location(it, 0) }
            else element.containingFile.virtualFile?.let { Location(it, element.textOffset) }
        }

        /** Adds what a member calls and returns the members it reaches. */
        suspend fun addOutgoing(from: Pointer): List<Pointer> {
            pointers.putIfAbsent(from.id, from)
            val (outgoing, boxes) = read {
                val outgoing = outgoingFrom(from.find() ?: return@read null, ::inProject)
                outgoing to outgoing.edges.map { box(it.target) }
            } ?: return emptyList()
            boxes.forEach(::add)
            outgoing.edges.forEach { add(it.from(from.id, it.target.id, Certainty.EXACT)) }
            unresolved += outgoing.unresolved
            update(from.id) { it.copy(libraryCalls = outgoing.libraryCalls, calleesShown = true) }
            return boxes.mapNotNull { it.pointer }.distinctBy { it.id }
        }

        /** Adds one step of callers. Above [MAX_SHOWN_CALLERS] they are only counted. */
        suspend fun addCallers(to: Pointer) {
            pointers.putIfAbsent(to.id, to)
            var complete = true
            val callers = callersOf(to) { complete = it } ?: return
            val show = callers.size <= MAX_SHOWN_CALLERS
            update(to.id) { it.copy(callerCount = callers.size, callersComplete = complete, callersShown = show) }
            if (show) callers.forEach(::addCaller)
        }

        private fun addCaller(caller: Pair<Box, List<MapEdge>>) {
            add(caller.first)
            caller.second.forEach(::add)
        }

        private suspend fun callersOf(to: Pointer, complete: (Boolean) -> Unit = {}): List<Pair<Box, List<MapEdge>>>? {
            class Found(val callers: List<Pointer>, val viaParent: Set<String>, val complete: Boolean)
            val found = read {
                val search = findCallers(to.find() ?: return@read null, scope, MAX_CALLER_REFERENCES, ::inProject)
                Found(search.callers.map(::pointerTo), search.viaParent, search.complete)
            } ?: return null
            complete(found.complete)
            return found.callers.filter { it.id != to.id }.mapNotNull { caller ->
                read {
                    val member = caller.find() ?: return@read null
                    val outgoing = outgoingFrom(member, ::inProject).edges
                    val exact = outgoing.filter { it.target.id == to.id }.map { it.from(caller.id, to.id, Certainty.EXACT) }
                    val possible = outgoing.filter { it.target.id in found.viaParent }
                        .map { it.from(caller.id, to.id, Certainty.POSSIBLE) }
                    (exact.ifEmpty { possible }).takeIf { it.isNotEmpty() }?.let { box(member) to it }
                }
            }
        }

        /** Counts what implements each method on the map. A single implementation gets a possible arrow. */
        suspend fun countImplementations() {
            for (pointer in pointers.values.filter { it.id !in counted }) {
                val (count, box) = read {
                    val found = findImplementations(pointer.find() ?: return@read null, scope, MAX_IMPLEMENTATIONS)
                    found.count to if (found.count == 1) found.members.singleOrNull()?.let(::box) else null
                } ?: continue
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

        private fun box(member: JavaMember): Box {
            val label = labels.members[member.id]
                ?: MapMember(member.id, member.classId, member.kind, member.signature, Status.EXISTING, contentHash = member.hash)
            val declaration = member.elements.first() as PsiMember
            return box(declaration.containingClass!!, label, pointerTo(member))
        }

        private fun box(cls: PsiClass, member: MapMember?, pointer: Pointer?): Box {
            val virtualFile = cls.containingFile.virtualFile
            val path = VfsUtilCore.getRelativePath(virtualFile, root) ?: virtualFile.path
            val file = labels.files[path] ?: placeOf(root, path).let { place ->
                MapFile(
                    path, path = path, status = Status.EXISTING, test = place.test,
                    packageName = (cls.containingFile as? PsiJavaFile)?.packageName.orEmpty(), module = place.module,
                )
            }
            val chain = generateSequence(cls) { it.containingClass }.map {
                val id = it.qualifiedName!!
                labels.classes[id] ?: MapClass(id, path, it.containingClass?.qualifiedName, it.name!!, it.mapKind())
            }
            return Box(file, chain.toList(), member, pointer)
        }
    }
}
