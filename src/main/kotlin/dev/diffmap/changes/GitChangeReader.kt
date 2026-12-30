package dev.diffmap.changes

import com.intellij.openapi.project.Project
import com.intellij.openapi.util.text.StringUtil
import com.intellij.openapi.vcs.VcsException
import com.intellij.openapi.vfs.VirtualFile
import dev.diffmap.lookUp
import git4idea.commands.Git
import git4idea.commands.GitBinaryHandler
import git4idea.commands.GitCommand
import git4idea.commands.GitCommandResult
import git4idea.commands.GitHandlerInputProcessorUtil
import git4idea.commands.GitLineHandler
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/** The tree with nothing in it, which stands in for the last commit before there is one. */
private const val EMPTY_TREE = "4b825dc642cb6eb9a060e54bf8d69288fbee4904"

private val BASE_CANDIDATES = listOf("origin/main", "origin/master", "origin/develop", "main", "master", "develop")

/** Few enough that the whole list fits in the pipe to Git before it starts to answer. */
private const val FILES_AT_ONCE = 200

/** Splits what `git cat-file --batch` prints: for each file a line that ends with its size in bytes, the file, and a line break. */
internal fun readBatch(answer: ByteArray, count: Int): List<String> {
    var at = 0
    return List(count) {
        val end = (at until answer.size).firstOrNull { answer[it] == '\n'.code.toByte() }
        val header = String(answer, at, (end ?: answer.size) - at, Charsets.UTF_8)
        val size = header.substringAfterLast(' ').toIntOrNull()
        if (end == null || size == null || end + 1 + size > answer.size) throw ChangesException("Git could not read the changes. $header")
        at = end + 1 + size + 1
        StringUtil.convertLineSeparators(String(answer, end + 1, size, Charsets.UTF_8))
    }
}

/** Reads changed files from one repository. It only runs Git commands that change nothing. */
class GitChangeReader(private val project: Project, private val root: VirtualFile) {

    /** [handles] picks the files whose content is needed. The rest are only counted. */
    suspend fun read(scope: Scope, handles: (path: String) -> Boolean): ChangeSet = withContext(Dispatchers.IO) {
        val head = if (run(GitCommand.REV_PARSE, "--verify", "--quiet", "HEAD").success()) "HEAD" else EMPTY_TREE
        var base: String? = null
        var branch: String? = null
        var commits = emptyList<String>()
        var alsoUnstaged = emptySet<String>()
        val oldRevision: String
        val newRevision: String?
        val entries: List<Entry>
        when (scope) {
            Scope.Uncommitted -> {
                oldRevision = head
                newRevision = null
                entries = withUntracked(diff(head))
            }
            Scope.Staged -> {
                oldRevision = head
                newRevision = "" // `:path` names the staged version.
                entries = diff("--cached", head)
                alsoUnstaged = split(output(GitCommand.DIFF, "--name-only", "-z")).toSet()
            }
            is Scope.Branch -> {
                base = scope.base ?: detectBase()
                oldRevision = splitPoint(base)
                newRevision = if (scope.includeUncommitted) null else "HEAD"
                branch = currentBranch()
                // Only the first line of each message, and never who wrote it.
                commits = output(GitCommand.LOG, "--reverse", "--no-merges", "--format=%s", "$oldRevision..HEAD").lines().filter { it.isNotBlank() }
                entries = if (scope.includeUncommitted) withUntracked(diff(oldRevision)) else diff(oldRevision, "HEAD")
            }
        }

        val (wanted, others) = entries.partition { handles(it.newPath) || handles(it.oldPath) }
        val texts = contents(wanted.flatMap { entry ->
            listOfNotNull(
                (oldRevision to entry.oldPath).takeIf { entry.type != 'A' },
                newRevision?.let { it to entry.newPath }?.takeIf { entry.type != 'D' },
            )
        })
        val files = wanted.map { entry ->
            FileChange(
                oldPath = entry.oldPath,
                newPath = entry.newPath,
                old = if (entry.type == 'A') null else Version.Text(texts.getValue(oldRevision to entry.oldPath)),
                new = when {
                    entry.type == 'D' -> null
                    newRevision == null -> Version.Working
                    else -> Version.Text(texts.getValue(newRevision to entry.newPath))
                },
                alsoUnstaged = entry.newPath in alsoUnstaged,
            )
        }
        ChangeSet(root, files, others.size, base, branch, commits)
    }

    /** The branch this one most likely started from. */
    suspend fun detectBase(): String = withContext(Dispatchers.IO) {
        val current = currentBranch()
        val remoteDefault = run(GitCommand.REV_PARSE, "--abbrev-ref", "origin/HEAD")
            .takeIf { it.success() }?.outputAsJoinedString?.trim()
        (listOfNotNull(remoteDefault) + BASE_CANDIDATES)
            .firstOrNull { it != current && run(GitCommand.REV_PARSE, "--verify", "--quiet", "$it^{commit}").success() }
            ?: throw ChangesException("No base branch was found for $current. Choose the branch to compare with.")
    }

    private fun currentBranch() = run(GitCommand.REV_PARSE, "--abbrev-ref", "HEAD").outputAsJoinedString.trim()

    /** Every branch the current one can be compared with. */
    suspend fun branches(): List<String> = withContext(Dispatchers.IO) {
        output(GitCommand.FOR_EACH_REF, "--format=%(refname:short)", "refs/heads", "refs/remotes").lines()
            .map { it.trim() }.filter { it.isNotEmpty() }
    }

    /** Where the current branch split from [base], so newer commits on the base do not count as changes. */
    private fun splitPoint(base: String): String {
        val result = run(GitCommand.MERGE_BASE, base, "HEAD")
        if (!result.success()) throw ChangesException("The current branch has no history in common with $base.")
        return result.outputAsJoinedString.trim()
    }

    private data class Entry(val type: Char, val oldPath: String, val newPath: String)

    private fun diff(vararg arguments: String): List<Entry> {
        val parts = split(output(GitCommand.DIFF, "--name-status", "-z", "-M", "--ignore-submodules", *arguments)).iterator()
        return buildList {
            while (parts.hasNext()) {
                val type = parts.next().first()
                val oldPath = parts.next()
                // Only renames and copies list two paths.
                val newPath = if (type == 'R' || type == 'C') parts.next() else oldPath
                add(Entry(if (type == 'C') 'A' else type, oldPath, newPath))
            }
        }
    }

    private fun withUntracked(tracked: List<Entry>): List<Entry> {
        val untracked = split(output(GitCommand.LS_FILES, "--others", "--exclude-standard", "-z")).toSet()
        // A file removed from Git but still on disk is listed as deleted and as untracked. It was only edited.
        val (kept, plain) = tracked.partition { it.type == 'D' && it.oldPath in untracked }
        val keptPaths = kept.map { it.oldPath }.toSet()
        return plain + kept.map { it.copy(type = 'M') } + (untracked - keptPaths).map { Entry('A', it, it) }
    }

    /** The text of each revision and path. One Git process answers for many files, because starting one for each is slow. */
    private suspend fun contents(files: List<Pair<String, String>>): Map<Pair<String, String>, String> {
        // Git is asked one line at a time, so the rare path with a line break in it needs a process of its own.
        val (single, many) = files.distinct().partition { '\n' in it.second }
        val alone = single.associateWith { (revision, path) -> output(GitCommand.CAT_FILE, "blob", "$revision:$path") }
        return alone + many.chunked(FILES_AT_ONCE).lookUp { chunk ->
            val handler = GitBinaryHandler(project, root, GitCommand.CAT_FILE)
            handler.setSilent(true)
            handler.addParameters("--batch")
            handler.setInputProcessor(GitHandlerInputProcessorUtil.writeLines(chunk.map { (revision, path) -> "$revision:$path" }, Charsets.UTF_8))
            val answer = try {
                handler.run()
            } catch (e: VcsException) {
                throw ChangesException("Git could not read the changes. ${e.message}")
            }
            chunk.zip(readBatch(answer, chunk.size))
        }.flatten()
    }

    private fun split(text: String) = text.split('\u0000').filter { it.isNotEmpty() }

    private fun output(command: GitCommand, vararg arguments: String): String {
        val result = run(command, *arguments)
        if (!result.success()) throw ChangesException("Git could not read the changes. ${result.errorOutputAsJoinedString}")
        return result.outputAsJoinedString
    }

    private fun run(command: GitCommand, vararg arguments: String): GitCommandResult {
        val handler = GitLineHandler(project, root, command)
        handler.setSilent(true)
        handler.setStdoutSuppressed(true)
        handler.addParameters(*arguments)
        return Git.getInstance().runCommand(handler)
    }
}
