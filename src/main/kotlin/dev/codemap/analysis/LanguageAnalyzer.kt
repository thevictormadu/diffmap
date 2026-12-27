package dev.codemap.analysis

import com.intellij.openapi.vfs.VirtualFile
import dev.codemap.changes.ChangeSet
import dev.codemap.model.MapModel

/** Turns the code of one language into the model. Nothing outside an implementation knows the language. */
interface LanguageAnalyzer {
    fun handles(path: String): Boolean

    /** The changed members, what they call and what calls them. */
    suspend fun mapChanges(changes: ChangeSet): CodeMap

    /** What a map should start from when the caret is at [offset]. */
    suspend fun startAt(file: VirtualFile, offset: Int): CaretStart

    /** The method at [offset], one step of callers and two of callees. [uncommitted] supplies the change labels. */
    suspend fun mapFromCaret(file: VirtualFile, offset: Int, uncommitted: ChangeSet): CodeMap
}

/** A map that can grow by one step at a time. Only one step may run at once. */
interface CodeMap {
    val model: MapModel

    suspend fun addCallers(id: String)
    suspend fun addCallees(id: String)
    suspend fun addImplementations(id: String)

    /** Every caller of [id], for the list behind a `37 callers` box. */
    suspend fun listCallers(id: String): List<Caller>
    suspend fun addCaller(id: String, callerId: String)

    /** Fills in the flows of [model] and which methods no test reaches. Adds nothing else to the map. */
    suspend fun findFlows()

    /** Adds the steps of a flow that are not on the map yet, with the calls between them. */
    suspend fun showFlow(id: String)

    /** The code of a member on the map, as the map shows it. Null when it is not there any more or has changed since. */
    suspend fun sourceOf(id: String): Source?

    /** Where a member, class or file is in the working code. Null when it is not there any more. */
    suspend fun locate(id: String): Location?
}

data class Caller(val id: String, val label: String, val path: String)

/** [calls] lists what it calls in this project. */
data class Source(val path: String, val hash: String, val code: String, val calls: List<Caller>)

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
