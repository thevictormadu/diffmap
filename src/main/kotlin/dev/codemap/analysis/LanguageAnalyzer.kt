package dev.codemap.analysis

import com.intellij.openapi.vfs.VirtualFile
import dev.codemap.changes.ChangeSet
import dev.codemap.model.MapModel

/** Turns the code of one language into the model. Nothing outside an implementation knows the language. */
interface LanguageAnalyzer {
    fun handles(path: String): Boolean

    /** The changed members, what they call and what calls them. */
    suspend fun mapChanges(changes: ChangeSet): MapModel

    /** What a map should start from when the caret is at [offset]. */
    suspend fun startAt(file: VirtualFile, offset: Int): CaretStart

    /** The method at [offset], one step of callers and two of callees. [uncommitted] supplies the change labels. */
    suspend fun mapFromCaret(file: VirtualFile, offset: Int, uncommitted: ChangeSet): MapModel
}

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
