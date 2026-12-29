package dev.diffmap.analysis

import com.intellij.openapi.vfs.VirtualFile
import dev.diffmap.model.MapClass
import dev.diffmap.model.MapEdge
import dev.diffmap.model.MapFile
import dev.diffmap.model.MapMember
import dev.diffmap.model.MapModel
import dev.diffmap.model.MemberKind
import dev.diffmap.walk.Stop
import dev.diffmap.walk.Walk

/** A map that can grow by one step at a time. Only one step may run at once. */
interface DiffMap {
    val model: MapModel

    suspend fun addCallers(id: String)
    suspend fun addCallees(id: String)
    suspend fun addImplementations(id: String)

    /** Every caller of [id], for the list behind a `37 callers` box. */
    suspend fun listCallers(id: String): List<Caller>
    suspend fun addCaller(id: String, callerId: String)

    /**
     * Fills in the flows of [model] and which methods no test reaches. Adds nothing else to the map. When the search is over,
     * [canTrust] says whether what was not found is really not there.
     */
    suspend fun findFlows(canTrust: () -> Boolean = { true })

    /** Adds the steps of a flow that are not on the map yet, with the calls between them. */
    suspend fun showFlow(id: String)

    /**
     * A walk through the calls of a member, which stops at the kinds of members that [stopsAt] accepts. Adds nothing to the map.
     * With [within], it keeps to the members that accepts. Null when the member is not in the working code.
     */
    suspend fun walkFrom(id: String, stopsAt: (MemberKind) -> Boolean, within: ((String) -> Boolean)? = null): Walk?

    /** What has to be on the map to show where a walk is. Adds nothing to the map itself, so the walk can end without a trace. */
    suspend fun walkedTo(stop: Stop): Walked

    /** The code of a member on the map, as the map shows it. Null when it is not there any more or has changed since. */
    suspend fun sourceOf(id: String): Source?

    /** Where a member, class or file is in the working code. Null when it is not there any more. */
    suspend fun locate(id: String): Location?
}

/** Boxes and arrows that a walk needs. [hops] are the arrows of the last call, and [names] is what there is to choose from. */
class Walked(
    val files: List<MapFile>, val classes: List<MapClass>, val members: List<MapMember>, val edges: List<MapEdge>,
    val hops: Set<Pair<String, String>>, val names: Map<String, String>,
)

/** The map with what a walk came across. What is on the map already stays as it is. */
internal fun MapModel.with(walked: Collection<Walked>): MapModel = copy(
    files = (files + walked.flatMap { it.files }).distinctBy { it.id },
    classes = (classes + walked.flatMap { it.classes }).distinctBy { it.id },
    members = (members + walked.flatMap { it.members }).distinctBy { it.id },
    edges = (edges + walked.flatMap { it.edges }).distinctBy { Triple(it.from, it.to, it.kind) },
)

data class Caller(val id: String, val label: String, val path: String)

/** [calls] lists what it calls in this project. */
data class Source(val path: String, val hash: String, val code: String, val calls: List<Caller>, val language: String)

data class Location(val file: VirtualFile, val offset: Int)

sealed interface CaretStart {
    data class Member(val id: String) : CaretStart

    /** The caret is in a class but outside its methods, so the developer picks one. */
    data class Choose(val options: List<Option>) : CaretStart
    data object Nothing : CaretStart

    data class Option(val id: String, val signature: String, val offset: Int)
}

/** Callers above this number are counted, not drawn. */
const val MAX_SHOWN_CALLERS = 10

/** A caller search stops after this many references and says so. */
const val MAX_CALLER_REFERENCES = 500

const val MAX_IMPLEMENTATIONS = 100

/** The search for entry points stops after climbing through this many members and says so. */
const val MAX_FLOW_MEMBERS = 500
