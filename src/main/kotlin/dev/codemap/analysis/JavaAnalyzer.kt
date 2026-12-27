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
import dev.codemap.changes.FileChange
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

    override suspend fun mapChanges(changes: ChangeSet): MapModel {
        val labels = compare(changes)
        val map = Builder(changes.root, labels)
        map.addChanges()
        for (member in labels.members.values.filter { it.status != Status.DELETED }) {
            val pointer = locate(changes.root, labels, member) ?: continue
            map.addOutgoing(pointer)
            map.addCallers(pointer)
        }
        map.addImplementations()
        return map.build(otherChangedFiles = changes.otherFiles)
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

    override suspend fun mapFromCaret(file: VirtualFile, offset: Int, uncommitted: ChangeSet): MapModel {
        val start = read {
            PsiManager.getInstance(project).findFile(file)?.findElementAt(offset)?.let(::enclosingMember)?.let(::pointerTo)
        } ?: throw IllegalArgumentException("There is no method at the caret.")
        val map = Builder(uncommitted.root, compare(uncommitted))
        val startId = map.addMember(start)
        map.addCallers(start)
        // A property only reads or sets its field, so there is nothing further to follow.
        map.addOutgoing(start).filter { it.id != startId && it.expandable }.forEach { map.addOutgoing(it) }
        map.addImplementations()
        return map.build(start = startId)
    }

    /** The code is read as the editor shows it, once indexes are ready. */
    private suspend fun <T> read(action: () -> T): T = constrainedReadAction(
        ReadConstraint.inSmartMode(project), ReadConstraint.withDocumentsCommitted(project), action = action,
    )

    // What changed

    private class Labels(val files: Map<String, MapFile>, val classes: Map<String, MapClass>, val members: Map<String, MapMember>)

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
            val (compared, test) = read {
                val comparison = compareFile(changes.root, change)
                (comparison.classes to comparison.members.map { it.toMapMember() }) to isTest(changes.root, path)
            }
            val status = when {
                change.old == null -> Status.NEW
                change.new == null -> Status.DELETED
                else -> Status.CHANGED
            }
            files[path] = MapFile(path, path = path, status = status, alsoUnstaged = change.alsoUnstaged, test = test)
            compared.first.forEach { classes[it.id] = MapClass(it.id, path, it.parentId, it.name, it.kind, it.status) }
            compared.second.forEach { members[it.id] = it }
        }
        return Labels(files, classes, members)
    }

    private fun compareFile(root: VirtualFile, change: FileChange): Comparison {
        val new = when (val version = change.new) {
            null -> null
            is Version.Text -> parse(version.text)
            Version.Working -> javaFile(root, change.newPath)
        }
        return compareJava(change.old?.let { parse(it.text) }, new)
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

    private fun isTest(root: VirtualFile, path: String): Boolean {
        // A deleted file is gone, but the folder it was in, or one above, still tells.
        val nearest = generateSequence(path) { it.substringBeforeLast('/', "").ifEmpty { null } }
            .firstNotNullOfOrNull { root.findFileByRelativePath(it) } ?: return false
        return ProjectFileIndex.getInstance(project).isInTestSourceContent(nearest)
    }

    // Collecting the map

    /** A box with everything around it, as plain data. */
    private class Box(val file: MapFile, val classes: List<MapClass>, val member: MapMember?, val pointer: Pointer?)

    private inner class Builder(private val root: VirtualFile, private val labels: Labels) {
        private val scope = GlobalSearchScope.projectScope(project)
        private val files = LinkedHashMap<String, MapFile>()
        private val classes = LinkedHashMap<String, MapClass>()
        private val members = LinkedHashMap<String, MapMember>()
        private val pointers = LinkedHashMap<String, Pointer>()
        private val edges = LinkedHashMap<Triple<String, String, EdgeKind>, MapEdge>()
        private val unresolved = LinkedHashSet<UnresolvedCall>()

        fun addChanges() {
            files += labels.files
            members += labels.members
            val changed = labels.classes.values.filter { it.status != Status.EXISTING }.map { it.id }
            (changed + members.values.map { it.classId }).forEach { id ->
                generateSequence(labels.classes[id]) { labels.classes[it.parentClassId] }.forEach { classes.putIfAbsent(it.id, it) }
            }
        }

        suspend fun addMember(pointer: Pointer): String {
            read { pointer.find()?.let(::box) }?.let(::add)
            return pointer.id
        }

        /** Adds what a member calls and returns the members it reaches. */
        suspend fun addOutgoing(from: Pointer): List<Pointer> {
            val (outgoing, boxes) = read {
                val outgoing = outgoingFrom(from.find() ?: return@read null, ::inProject)
                outgoing to outgoing.edges.map { box(it.target) }
            } ?: return emptyList()
            boxes.forEach(::add)
            outgoing.edges.forEach { add(it.from(from.id, it.target.id, Certainty.EXACT)) }
            unresolved += outgoing.unresolved
            members.computeIfPresent(from.id) { _, member -> member.copy(libraryCalls = outgoing.libraryCalls) }
            return boxes.mapNotNull { it.pointer }.distinctBy { it.id }
        }

        /** Adds one step of callers. Above [MAX_SHOWN_CALLERS] they are only counted. */
        suspend fun addCallers(to: Pointer) {
            class Found(val callers: List<Pointer>, val viaParent: Set<String>, val complete: Boolean)
            val found = read {
                val search = findCallers(to.find() ?: return@read null, scope, MAX_CALLER_REFERENCES, ::inProject)
                Found(search.callers.map(::pointerTo), search.viaParent, search.complete)
            } ?: return

            val callers = found.callers.filter { it.id != to.id }.mapNotNull { caller ->
                read {
                    val member = caller.find() ?: return@read null
                    val outgoing = outgoingFrom(member, ::inProject).edges
                    val exact = outgoing.filter { it.target.id == to.id }.map { it.from(caller.id, to.id, Certainty.EXACT) }
                    val possible = outgoing.filter { it.target.id in found.viaParent }
                        .map { it.from(caller.id, to.id, Certainty.POSSIBLE) }
                    (exact.ifEmpty { possible }).takeIf { it.isNotEmpty() }?.let { box(member) to it }
                }
            }
            members.computeIfPresent(to.id) { _, member ->
                member.copy(callerCount = callers.size, callersComplete = found.complete)
            }
            if (callers.size > MAX_SHOWN_CALLERS) return
            for ((box, arrows) in callers) {
                add(box)
                arrows.forEach(::add)
            }
        }

        /** Counts what implements each method on the map. A single implementation gets a possible arrow. */
        suspend fun addImplementations() {
            for (pointer in pointers.values.toList()) {
                val (count, box) = read {
                    val found = findImplementations(pointer.find() ?: return@read null, scope, MAX_IMPLEMENTATIONS)
                    found.count to found.single?.let(::box)
                } ?: continue
                members.computeIfPresent(pointer.id) { _, member -> member.copy(implementationCount = count) }
                if (box?.member == null) continue
                add(box)
                add(MapEdge(pointer.id, box.member.id, EdgeKind.CALLS, Certainty.POSSIBLE))
            }
        }

        fun build(start: String? = null, otherChangedFiles: Int = 0) = MapModel(
            files = files.values.toList(),
            classes = classes.values.toList(),
            members = members.values.toList(),
            edges = edges.values.toList(),
            unresolved = unresolved.toList(),
            start = start,
            otherChangedFiles = otherChangedFiles,
        )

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
            val file = labels.files[path] ?: MapFile(path, path = path, status = Status.EXISTING, test = isTest(root, path))
            val chain = generateSequence(cls) { it.containingClass }.map {
                val id = it.qualifiedName!!
                labels.classes[id] ?: MapClass(id, path, it.containingClass?.qualifiedName, it.name!!, it.mapKind())
            }
            return Box(file, chain.toList(), member, pointer)
        }
    }
}
