package dev.diffmap.analysis

import com.intellij.openapi.extensions.ExtensionPointName
import com.intellij.openapi.project.Project
import com.intellij.openapi.vfs.VirtualFile
import dev.diffmap.attention.remoteReasonsInChange
import dev.diffmap.model.CallSite
import dev.diffmap.model.Certainty
import dev.diffmap.model.ClassKind
import dev.diffmap.model.EdgeKind
import dev.diffmap.model.MemberKind
import dev.diffmap.model.UnresolvedCall
import kotlinx.serialization.Serializable

/**
 * A language that another program reads, so the IDE has none of its code. That program answers with finished data.
 *
 * Each question takes several members at once, because every question is a trip to the other program. Answers come in the
 * order asked, with null for what is not in the working code. Nothing here needs a read action. An implementation waits
 * until its program is ready, and fails with a message for the developer when it cannot answer, rather than leave
 * something out. Paths are absolute.
 */
internal interface RemoteLanguage : ChangeRules<RemoteClass, RemoteMember> {
    /** As in "No uncommitted Java changes". */
    val name: String

    override fun reasonsInChange(old: RemoteMember, new: RemoteMember) = remoteReasonsInChange(old.facts, new.facts, onClass = false)
    override fun reasonsInChange(old: RemoteClass, new: RemoteClass) = remoteReasonsInChange(old.facts, new.facts, onClass = true)

    fun handles(path: String): Boolean

    /** Whole files, with all that is needed to compare them. */
    suspend fun read(project: Project, versions: List<RemoteVersion>): List<RemoteFile?>

    suspend fun startAt(project: Project, file: VirtualFile, offset: Int): CaretStart

    suspend fun members(project: Project, ids: List<String>): List<RemoteBox?>

    /** Everything each member calls, creates, reads and writes, in the order it runs. */
    suspend fun calls(project: Project, ids: List<String>): List<RemoteCalls?>

    /** One step of callers for each member. Each search stops after [limit] references. */
    suspend fun callers(project: Project, ids: List<String>, limit: Int): List<RemoteCallers?>

    suspend fun implementations(project: Project, ids: List<String>, limit: Int): List<RemoteImplementations?>

    /** Where a member or a class is. */
    suspend fun locate(project: Project, id: String): Location?
}

internal val REMOTE_LANGUAGES = ExtensionPointName.create<RemoteLanguage>("dev.diffmap.remoteLanguage")

internal fun remoteLanguageFor(path: String): RemoteLanguage? = REMOTE_LANGUAGES.extensionList.firstOrNull { it.handles(path) }

/** [text] is null for the working version, which the other program knows better, with its unsaved edits. */
@Serializable
internal class RemoteVersion(val path: String, val text: String?)

/**
 * [classes] has the nested classes too, outer ones first. It is empty where only the place of something matters. [onlyClass]
 * and [classNames] are for the same in [dev.diffmap.model.MapFile]. A class that is spread over several files is one class in each of them.
 */
@Serializable
internal class RemoteFile(
    val path: String, val packageName: String = "", val module: String = "", val layer: String? = null, val test: Boolean = false,
    val classes: List<RemoteClass> = emptyList(), val onlyClass: String? = null, val classNames: Map<String, String> = emptyMap(),
)

/** [header], [facts] and [members] are only filled in by [RemoteLanguage.read]. */
@Serializable
internal class RemoteClass(
    override val id: String, override val parentId: String?, override val name: String, override val kind: ClassKind,
    override val nameInFile: String = name, override val isAbstract: Boolean = false, val facts: RemoteFacts? = null,
    override val header: List<String> = emptyList(), override val members: List<RemoteMember> = emptyList(),
) : ClassVersion<RemoteMember>

/**
 * [tokens], [bodyTokens], [facts] and [code] are only filled in by [RemoteLanguage.read]. The [hash] is always there and is the same
 * whichever question it answers. [reasons] say why to look hard at the code itself, and [entryLabel] what a flow that
 * starts here is called. [hasBody] is false for what is only declared, as in an interface.
 */
@Serializable
internal class RemoteMember(
    override val id: String, override val classId: String, override val kind: MemberKind, override val signature: String,
    override val hash: String, override val returns: String? = null, val reasons: List<String> = emptyList(), val entryLabel: String? = null,
    val facts: RemoteFacts? = null,
    override val tokens: List<String> = emptyList(), override val bodyTokens: List<String> = emptyList(), val code: String = "",
    override val declared: List<String> = listOf(signature), val hasBody: Boolean = true,
) : MemberVersion

/**
 * What the rules that compare two versions need to know about one of them. [verb] and [paths] are the web mapping, if there
 * is one. [access] and [transactions] hold what is written about each, and [contract] what other code counts on, or null
 * when no other code can use it.
 */
@Serializable
internal class RemoteFacts(
    val verb: String? = null, val paths: List<String>? = null, val access: List<String> = emptyList(), val transactions: List<String> = emptyList(),
    val validations: Int = 0, val conditions: Int = 0, val contract: String? = null,
)

/** A member with everything around it. [classes] starts with its own class. Without a [member], it is about that class. */
@Serializable
internal class RemoteBox(val file: RemoteFile, val classes: List<RemoteClass>, val member: RemoteMember?) {
    val id get() = member?.id ?: classes.first().id
}

@Serializable
internal class RemoteCall(
    val to: RemoteBox, val kind: EdgeKind, val order: Int, val context: String? = null, val callSites: List<CallSite> = emptyList(),
    val certainty: Certainty = Certainty.EXACT,
)

@Serializable
internal class RemoteCalls(val edges: List<RemoteCall>, val unresolved: List<UnresolvedCall> = emptyList(), val libraryCalls: List<String> = emptyList())

/** [viaParent] holds the interface or parent methods the member can be called through. */
@Serializable
internal class RemoteCallers(val callers: List<RemoteBox>, val viaParent: Set<String> = emptySet(), val complete: Boolean = true)

/** [count] can be more than the [members], for what has no box. */
@Serializable
internal class RemoteImplementations(val count: Int, val members: List<RemoteBox>)
