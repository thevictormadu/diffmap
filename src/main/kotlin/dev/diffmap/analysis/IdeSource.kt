package dev.diffmap.analysis

import com.intellij.openapi.application.ReadConstraint
import com.intellij.openapi.application.constrainedReadAction
import com.intellij.openapi.project.Project
import com.intellij.openapi.roots.ProjectFileIndex
import com.intellij.openapi.vfs.VfsUtilCore
import com.intellij.openapi.vfs.VirtualFile
import com.intellij.psi.PsiElement
import com.intellij.psi.PsiFile
import com.intellij.psi.PsiManager
import com.intellij.psi.SmartPointerManager
import com.intellij.psi.SmartPsiElementPointer
import com.intellij.psi.search.GlobalSearchScope
import dev.diffmap.attention.attentionOf
import dev.diffmap.lookUp
import dev.diffmap.model.Certainty
import dev.diffmap.model.ClassKind
import dev.diffmap.model.MapClass
import dev.diffmap.model.MapEdge
import dev.diffmap.model.MapFile
import dev.diffmap.model.MapMember
import dev.diffmap.model.MemberKind
import dev.diffmap.model.Status
import java.util.concurrent.ConcurrentHashMap

/** The code of a project as the IDE itself reads it. Everything but [read] needs a read action. */
internal class IdeCode(private val project: Project) {
    /** The code is read as the editor shows it, once indexes are ready. */
    suspend fun <T> read(action: () -> T): T = constrainedReadAction(
        ReadConstraint.inSmartMode(project), ReadConstraint.withDocumentsCommitted(project), action = action,
    )

    fun elementAt(file: VirtualFile, offset: Int): PsiElement? = PsiManager.getInstance(project).findFile(file)?.findElementAt(offset)

    fun parse(language: LanguageAnalyzer, text: String, root: VirtualFile, path: String): PsiFile =
        language.parse(project, text, path).asVersionOf("${root.path}/$path")

    /** Null when no language here can read it. */
    fun workingFile(root: VirtualFile, path: String): PsiFile? =
        if (languageFor(path) != null) root.findFileByRelativePath(path)?.let { PsiManager.getInstance(project).findFile(it) } else null

    fun classesOf(root: VirtualFile, path: String): List<CodeClass> =
        workingFile(root, path)?.let { languageFor(path)?.classesIn(it) }.orEmpty()

    class Place(val test: Boolean, val module: String)

    /** A deleted file is gone, but the folder it was in, or one above, still tells where it belonged. */
    fun placeOf(root: VirtualFile, path: String): Place {
        val nearest = generateSequence(path) { it.substringBeforeLast('/', "").ifEmpty { null } }
            .firstNotNullOfOrNull { root.findFileByRelativePath(it) } ?: return Place(false, "")
        val index = ProjectFileIndex.getInstance(project)
        // Gradle imports the main and test code of one module as two.
        val module = index.getModuleForFile(nearest)?.name.orEmpty().removeSuffix(".main").removeSuffix(".test")
        return Place(index.isInTestSourceContent(nearest) || languageFor(path)?.isTest(path) == true, module)
    }

    fun pointerTo(member: CodeMember) =
        Pointer(member.id, member.kind, member.language, SmartPointerManager.createPointer(member.elements.first()))
}

/** Members only come from a language, so theirs is always known. */
internal val CodeMember.language get() = languageOf(elements.first())!!

/** Finds its member again in each read action. */
internal class Pointer(
    id: String, kind: MemberKind, val language: LanguageAnalyzer, private val element: SmartPsiElementPointer<PsiElement>,
) : Handle(id, kind) {
    fun find(): CodeMember? = element.element?.let(language::memberOf)
}

/**
 * Reads the working code through the [LanguageAnalyzer] of each file. Callers and calls can lead from one language to another.
 *
 * Work is split into many short read actions, so typing is never blocked and a cancelled map stops quickly.
 * A read action may run again from the start, so each one only returns plain data and pointers.
 */
internal class IdeSource(
    private val project: Project, private val code: IdeCode, private val root: VirtualFile, private val labels: Labels,
) : CodeSource {
    private val scope = GlobalSearchScope.projectScope(project)

    /** Searches that were done for the map, which the flows need too. */
    private val searched: MutableMap<String, Search> = ConcurrentHashMap()

    private suspend fun <T> read(action: () -> T): T = code.read(action)
    private fun Handle.find(): CodeMember? = (this as Pointer).find()

    override suspend fun handlesOf(members: List<Pair<MapMember, String>>): List<Handle> = members.lookUp { (member, path) ->
        read { code.classesOf(root, path).firstOrNull { it.id == member.classId }?.members?.firstOrNull { it.id == member.id }?.let(code::pointerTo) }
    }.filterNotNull()

    override suspend fun box(handle: Handle): Box? = read { handle.find()?.let(::box) }

    override suspend fun calls(from: Handle): Calls? = read {
        val outgoing = outgoingFrom(from.find() ?: return@read null)
        Calls(
            outgoing.edges.map { Call(it.target.id, box(it.target), it.kind, it.certainty, it.order, it.context, it.callSites) },
            outgoing.unresolved, outgoing.libraryCalls,
        )
    }

    override suspend fun search(to: Handle): Search? = searched[to.id] ?: read {
        val search = (to as Pointer).language.findCallers(to.find() ?: return@read null, scope, MAX_CALLER_REFERENCES, ::inProject)
        Search(search.callers.map(code::pointerTo), search.viaParent, search.complete)
    }?.also { searched[to.id] = it }

    /** Fills in [searched] for methods that share their name with others. The rest are searched when they are needed. */
    override suspend fun prepareSearch(handles: List<Handle>) {
        val byName = handles.filter { it.kind == MemberKind.METHOD && it.id !in searched }
            .groupBy { (it as Pointer).language to it.id.substringAfter('#').substringBefore('(') }
        byName.entries.filter { it.value.size > 1 }.lookUp { (key, group) ->
            read {
                val members = group.mapNotNull { handle -> handle.find()?.let { handle.id to it } }
                val searches = key.first.findCallersTogether(members.map { it.second }, project, scope, MAX_CALLER_REFERENCES, ::inProject)
                members.map { it.first }.zip(searches.orEmpty()).map { (id, search) ->
                    id to Search(search.callers.map(code::pointerTo), search.viaParent, search.complete)
                }
            }.forEach { (id, found) -> searched[id] = found }
        }
    }

    override suspend fun calling(to: Handle, search: Search): List<Pair<Box, List<MapEdge>>> =
        search.callers.filter { it.id != to.id }.mapNotNull { caller ->
            read {
                val member = caller.find() ?: return@read null
                val outgoing = outgoingFrom(member).edges
                val exact = outgoing.filter { it.target.id == to.id }.map { it.from(caller.id, to.id, it.certainty) }
                val possible = outgoing.filter { it.target.id in search.viaParent }
                    .map { it.from(caller.id, to.id, Certainty.POSSIBLE) }
                (exact.ifEmpty { possible }).takeIf { it.isNotEmpty() }?.let { box(member) to it }
            }
        }

    override suspend fun implementations(of: Handle, onlySingle: Boolean): Implementing? = read {
        val found = implementationsOf(of.find() ?: return@read null)
        Implementing(found.count, if (onlySingle && found.count != 1) emptyList() else found.members.map(::box))
    }

    override suspend fun hasBody(handle: Handle): Boolean = read { handle.find()?.bodyTokens?.isNotEmpty() == true }

    override suspend fun steps(handles: List<Handle>): List<Step> = read { handles.mapNotNull { it.find()?.let(::stepOf) } }

    private fun stepOf(member: CodeMember) = Step(code.pointerTo(member), member.language.entryLabel(member), isTest(member))

    override suspend fun follow(from: Handle): Followed? = read {
        val member = from.find() ?: return@read null
        val called = outgoingFrom(member).edges.mapNotNull { edge ->
            (edge.target as? Target.Member)?.let { it.member to edge.from(from.id, it.id, edge.certainty) }
        }
        val implementing = implementationsOf(member).members.map { it to implementedBy(from.id, it.id) }
        Followed(box(member), (called + implementing).map { (to, edge) -> stepOf(to) to edge })
    }

    override suspend fun sourceOf(shown: MapMember, path: String, handle: Handle?): Source? = read {
        val working = handle?.find()
        val language = languageFor(path)
        val onMap = labels.texts[path]?.let { text -> language?.let { it.classesIn(code.parse(it, text, root, path)) } }
        val member = onMap?.flatMap { it.members }?.firstOrNull { it.id == shown.id } ?: working
        if (member == null || member.hash != shown.contentHash) return@read null
        // Only the working files can be resolved, so what a staged version calls comes from there.
        val calls = working?.let { outgoingFrom(it) }?.edges.orEmpty().mapNotNull { edge -> (edge.target as? Target.Member)?.let { callerOf(box(it.member), withType = true) } }
        Source(path, member.hash, member.code, calls.distinctBy { it.id }, language?.name.orEmpty())
    }

    override suspend fun locate(handle: Handle): Location? = read { handle.find()?.elements?.first()?.let(::locationOf) }

    override suspend fun locate(cls: MapClass): Location? =
        read { code.classesOf(root, cls.fileId).firstOrNull { it.id == cls.id }?.declaration?.let(::locationOf) }

    private fun locationOf(element: PsiElement) = element.containingFile.virtualFile?.let { Location(it, element.textOffset) }

    private fun inProject(element: PsiElement): Boolean {
        val file = element.containingFile?.virtualFile ?: return false
        val index = ProjectFileIndex.getInstance(project)
        val language = languageFor(file.path)
        return if (language?.inSourceFolders == false) index.isInContent(file) else index.isInSourceContent(file)
    }

    private fun outgoingFrom(member: CodeMember) = member.language.outgoingFrom(member, ::inProject)

    private fun implementationsOf(member: CodeMember) = member.language.findImplementations(member, scope, MAX_IMPLEMENTATIONS)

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
        return box(member.owner, label, code.pointerTo(member))
    }

    private fun isTest(member: CodeMember) = member.elements.first().containingFile.virtualFile
        ?.let { ProjectFileIndex.getInstance(project).isInTestSourceContent(it) || languageFor(it.path)?.isTest(it.path) == true } == true

    private fun box(cls: CodeClass, member: MapMember?, handle: Handle?): Box {
        val psiFile = cls.declaration.containingFile
        val virtualFile = psiFile.virtualFile
        val path = VfsUtilCore.getRelativePath(virtualFile, root) ?: virtualFile.path
        val file = labels.files[path] ?: code.placeOf(root, path).let { place ->
            val language = languageOf(psiFile)
            MapFile(
                path, path = path, status = Status.EXISTING, test = place.test,
                packageName = language?.packageOf(psiFile).orEmpty(), module = place.module, layer = language?.layerOf(psiFile),
                onlyClass = language?.let { onlyClassIn(psiFile, path, it) }, classNames = language?.let { classNamesIn(psiFile, it) }.orEmpty(),
            )
        }
        val chain = generateSequence(cls) { it.parent }.map { labels.classes[it.id] ?: MapClass(it.id, path, it.parent?.id, it.name, it.kind, abstract = it.kind == ClassKind.CLASS && it.isAbstract) }
        return Box(file, chain.toList(), member, handle)
    }
}
