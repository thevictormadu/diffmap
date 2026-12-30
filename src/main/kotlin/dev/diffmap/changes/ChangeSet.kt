package dev.diffmap.changes

import com.intellij.openapi.vfs.VirtualFile

/** Which Git changes a map starts from. */
sealed interface Scope {
    data object Uncommitted : Scope
    data object Staged : Scope

    /** Everything since the branch split from [base]. A null base is detected. */
    data class Branch(val base: String? = null, val includeUncommitted: Boolean = true) : Scope
}

/** One side of a changed file. */
sealed interface Version {
    /** The file on disk, read through the IDE so unsaved edits count. */
    data object Working : Version
    data class Text(val text: String) : Version
}

/** [old] is null for a new file and [new] is null for a deleted one. */
data class FileChange(
    val oldPath: String,
    val newPath: String,
    val old: Version.Text?,
    val new: Version?,
    val alsoUnstaged: Boolean = false,
)

/**
 * Paths are relative to [root]. For a [Scope.Branch], [base] is the branch it was compared with, [branch] its own name,
 * and [commits] the first line of each commit message since the split, oldest first.
 */
data class ChangeSet(
    val root: VirtualFile, val files: List<FileChange>, val otherFiles: Int, val base: String? = null, val branch: String? = null, val commits: List<String> = emptyList(),
)

/** The changes could not be read. The message is written for the developer. */
class ChangesException(message: String) : Exception(message)
