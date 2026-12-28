package dev.diffmap.analysis

import dev.diffmap.model.CallSite
import dev.diffmap.model.Certainty
import dev.diffmap.model.EdgeKind
import dev.diffmap.model.MapClass
import dev.diffmap.model.MapEdge
import dev.diffmap.model.MapFile
import dev.diffmap.model.MapMember
import dev.diffmap.model.MemberKind
import dev.diffmap.model.UnresolvedCall

/**
 * Answers questions about the working code for one map, as plain data that already has the labels of the changes.
 * [IdeSource] reads the IDE's own code, and [RemoteSource] asks another program.
 */
internal interface CodeSource {
    /** Finds changed members in the working code, each with the path of its file. One that is not there is left out. */
    suspend fun handlesOf(members: List<Pair<MapMember, String>>): List<Handle>

    suspend fun box(handle: Handle): Box?
    suspend fun calls(from: Handle): Calls?

    /** Who may use a member. A search is done once for each map. */
    suspend fun search(to: Handle): Search?

    /** The callers that [search] found, with their arrows to the member. */
    suspend fun calling(to: Handle, search: Search): List<Pair<Box, List<MapEdge>>>

    /** Fills in the boxes only if there is no more than one, when [onlySingle] is true. */
    suspend fun implementations(of: Handle, onlySingle: Boolean): Implementing?

    /** Whether there is code in a member, and not only its declaration, as in an interface. */
    suspend fun hasBody(handle: Handle): Boolean

    /** What the flows need to know. A member that is gone is left out. */
    suspend fun steps(handles: List<Handle>): List<Step>
    suspend fun follow(from: Handle): Followed?

    /** The code of the version on the map. Null when it is no longer the one that is [shown]. */
    suspend fun sourceOf(shown: MapMember, path: String, handle: Handle?): Source?

    suspend fun locate(handle: Handle): Location?
    suspend fun locate(cls: MapClass): Location?

    /** Say what is asked next, so that it can be looked up together. They change no answer. */
    suspend fun prepareSearch(handles: List<Handle>) = Unit
    suspend fun prepareCalls(handles: List<Handle>) = Unit
    suspend fun prepareImplementations(handles: List<Handle>) = Unit
}

/** A member in the working code, to ask its [CodeSource] about. */
internal abstract class Handle(val id: String, val kind: MemberKind) {
    val expandable get() = kind == MemberKind.METHOD || kind == MemberKind.CONSTRUCTOR
}

/** A box with everything around it. */
internal class Box(val file: MapFile, val classes: List<MapClass>, val member: MapMember?, val handle: Handle?)

/** [to] is the id of a member or, for a constructor nobody wrote, of a class. */
internal class Call(
    val to: String, val box: Box, val kind: EdgeKind, val certainty: Certainty, val order: Int, val context: String?, val callSites: List<CallSite>,
) {
    fun edge(from: String) = MapEdge(from, to, kind, certainty, order, context, callSites)
}

internal class Calls(val calls: List<Call>, val unresolved: List<UnresolvedCall>, val libraryCalls: List<String>)

internal class Search(val callers: List<Handle>, val viaParent: Set<String>, val complete: Boolean)

internal class Implementing(val count: Int, val boxes: List<Box>)

internal class Step(val handle: Handle, val label: String?, val test: Boolean)

/** [calls] has what a member calls, then what implements it. */
internal class Followed(val box: Box, val calls: List<Pair<Step, MapEdge>>)

/** What changed. [texts] holds the files whose version on the map is not the working one, such as staged files. */
internal class Labels(
    val files: Map<String, MapFile>, val classes: Map<String, MapClass>, val members: Map<String, MapMember>, val texts: Map<String, String>,
)

/** For the list behind a `37 callers` box, and for what a member calls. */
internal fun callerOf(box: Box, withType: Boolean = false): Caller {
    val member = box.member!!
    val type = member.returns?.takeIf { withType }?.let { ": $it" }.orEmpty()
    return Caller(member.id, "${box.classes.first().name}.${member.signature}$type", box.file.path)
}

internal fun implementedBy(from: String, to: String) = MapEdge(from, to, EdgeKind.CALLS, Certainty.POSSIBLE)
