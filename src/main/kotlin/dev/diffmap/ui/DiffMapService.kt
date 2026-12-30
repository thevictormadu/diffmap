package dev.diffmap.ui

import com.intellij.ide.ActivityTracker
import com.intellij.diff.DiffContentFactory
import com.intellij.diff.DiffManager
import com.intellij.diff.contents.DiffContent
import com.intellij.diff.requests.SimpleDiffRequest
import com.intellij.diff.util.DiffUserDataKeys
import com.intellij.diff.util.Side
import com.intellij.dvcs.repo.VcsRepositoryManager
import com.intellij.dvcs.repo.VcsRepositoryMappingListener
import com.intellij.openapi.Disposable
import com.intellij.openapi.application.EDT
import com.intellij.ide.util.PropertiesComponent
import com.intellij.openapi.application.PathManager
import com.intellij.openapi.application.readAction
import com.intellij.openapi.components.Service
import com.intellij.openapi.components.service
import com.intellij.openapi.components.serviceIfCreated
import com.intellij.openapi.diagnostic.logger
import com.intellij.openapi.editor.EditorFactory
import com.intellij.openapi.editor.ScrollType
import com.intellij.openapi.editor.event.DocumentEvent
import com.intellij.openapi.editor.event.DocumentListener
import com.intellij.openapi.fileEditor.FileDocumentManager
import com.intellij.openapi.fileEditor.FileEditorManager
import com.intellij.openapi.fileEditor.OpenFileDescriptor
import com.intellij.openapi.fileTypes.FileTypeManager
import com.intellij.openapi.options.ShowSettingsUtil
import com.intellij.openapi.project.Project
import com.intellij.openapi.project.ProjectManager
import com.intellij.openapi.project.guessProjectDir
import com.intellij.openapi.ui.popup.JBPopup
import com.intellij.openapi.ui.popup.JBPopupFactory
import com.intellij.openapi.util.Disposer
import com.intellij.openapi.util.Pair
import com.intellij.openapi.vfs.VfsUtilCore
import com.intellij.openapi.vfs.VirtualFile
import com.intellij.openapi.vfs.VirtualFileManager
import com.intellij.openapi.vfs.newvfs.BulkFileListener
import com.intellij.openapi.vfs.newvfs.events.VFileContentChangeEvent
import com.intellij.openapi.vfs.newvfs.events.VFileEvent
import com.intellij.openapi.wm.ToolWindow
import com.intellij.openapi.wm.ToolWindowManager
import com.intellij.platform.ide.progress.withBackgroundProgress
import com.intellij.ui.awt.RelativePoint
import dev.diffmap.analysis.CaretStart
import dev.diffmap.analysis.DiffMap
import dev.diffmap.analysis.MapBuilder
import dev.diffmap.analysis.NO_LANGUAGES
import dev.diffmap.analysis.Source
import dev.diffmap.analysis.anyOf
import dev.diffmap.analysis.languageFor
import dev.diffmap.analysis.languageNames
import dev.diffmap.analysis.Walked
import dev.diffmap.analysis.with
import dev.diffmap.changes.ChangeSet
import dev.diffmap.changes.ChangesException
import dev.diffmap.changes.FileChange
import dev.diffmap.changes.GitChangeReader
import dev.diffmap.changes.Scope
import dev.diffmap.changes.Version
import dev.diffmap.changes.changedLines
import dev.diffmap.explain.Called
import dev.diffmap.explain.ChangedFile
import dev.diffmap.explain.Connection
import dev.diffmap.explain.ConnectionSource
import dev.diffmap.explain.Consent
import dev.diffmap.explain.Excludes
import dev.diffmap.explain.Explainer
import dev.diffmap.explain.ExplanationException
import dev.diffmap.explain.ExplanationStore
import dev.diffmap.explain.FlowSource
import dev.diffmap.explain.Found
import dev.diffmap.explain.MethodSource
import dev.diffmap.explain.Outcome
import dev.diffmap.explain.Prepared
import dev.diffmap.explain.PreparedSummary
import dev.diffmap.explain.Preview
import dev.diffmap.explain.Skipped
import dev.diffmap.explain.Summary
import dev.diffmap.explain.SummaryStore
import dev.diffmap.explain.countMasks
import dev.diffmap.explain.mask
import dev.diffmap.explain.prepare
import dev.diffmap.explain.prepareComparison
import dev.diffmap.explain.prepareSummary
import dev.diffmap.loading.LoadState
import dev.diffmap.loading.Loaded
import dev.diffmap.loading.ProjectLoading
import dev.diffmap.model.MapEdge
import dev.diffmap.model.MapFlow
import dev.diffmap.model.MapGroup
import dev.diffmap.model.MapMember
import dev.diffmap.model.MapModel
import dev.diffmap.model.MemberKind
import dev.diffmap.model.Status
import dev.diffmap.review.ReviewProgress
import dev.diffmap.review.Reviewable
import dev.diffmap.review.StartHere
import dev.diffmap.review.reviewablesOf
import dev.diffmap.review.whereToStart
import dev.diffmap.view.Around
import dev.diffmap.view.Explainable
import dev.diffmap.view.GroupBy
import dev.diffmap.view.Grouping
import dev.diffmap.view.PictureHidden
import dev.diffmap.view.Projection
import dev.diffmap.view.Toggles
import dev.diffmap.view.ViewOptions
import dev.diffmap.view.around
import dev.diffmap.view.canBeExplained
import dev.diffmap.view.collapsedAfterRefresh
import dev.diffmap.view.connectionId
import dev.diffmap.view.count
import dev.diffmap.view.deletedRow
import dev.diffmap.view.explainable
import dev.diffmap.view.fileOfAnchor
import dev.diffmap.view.initiallyCollapsed
import dev.diffmap.view.isRow
import dev.diffmap.view.label
import dev.diffmap.view.PictureExplanation
import dev.diffmap.view.project
import dev.diffmap.view.unchangedRow
import dev.diffmap.view.WalkOnMap
import dev.diffmap.walk.Walk
import git4idea.repo.GitRepository
import git4idea.repo.GitRepositoryChangeListener
import git4idea.repo.GitRepositoryManager
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.security.MessageDigest
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicLong

const val TOOL_WINDOW_ID = "DiffMap"
private val LOG = logger<DiffMapService>()

/** Where a map starts. */
sealed interface Start {
    data class Changes(val scope: Scope) : Start
    data class Caret(val file: VirtualFile, val offset: Int) : Start
}

/** Why the last request for explanations failed. */
class ExplainNote(val text: String)

private const val CHECK_WAITS = "The check for missing tests waits until then."
private const val CHECK_LEFT_OUT = "The check for missing tests was left out."

/** How many maps Back can return to. */
private const val MAX_HISTORY = 20

/** Why the map may not be complete, and whether drawing it again helps. */
class LoadNote(val text: String, val canRefresh: Boolean)

/** How many methods of one map are explained without being asked for. They fit in one or two requests. */
internal const val MAX_AUTOMATIC = 25

private const val OPEN_IN_DIFF = "dev.diffmap.open.in.diff"

/** How long a press of a walk may take, in milliseconds, before the window says that it is still looking. */
private const val PATIENCE = 300L

/** A walk as the window shows it. [options] is what there is to choose from, each with its name. */
internal class Walking(val walk: Walk, val walked: List<Walked>, val visited: Set<String>) {
    // Taken now, because the next press changes the walk in the background.
    val stop = walk.stop
    val canGoOn = walk.canGoOn
    val canSkip = walk.canSkip
    val canGoOut = walk.canGoOut
    val canGoBack = walk.canGoBack
    val options: List<kotlin.Pair<String, String>> = stop.choice?.options.orEmpty().map { it to walked.last().names.getValue(it) }

    fun to(next: Walked) = Walking(walk, walked + next, visited + walk.stop.path + listOfNotNull(walk.stop.through))
    fun onMap() = WalkOnMap(visited, stop.path, walked.last().hops)
}

/** What the window shows besides the map itself. */
interface DiffMapListener {
    fun mapChanged(projection: Projection, fresh: Boolean)
    fun select(id: String)

    /** Shown instead of a map, for example when nothing has changed. */
    fun messageShown(text: String)

    /** Busy, out of date, explaining, or able to go back. */
    fun stateChanged()
}

/**
 * The map that is open in a project. State is only touched on the interface thread; Git and analysis run in the
 * background, one piece of work at a time, and starting something new cancels what was running.
 */
@Service(Service.Level.PROJECT)
class DiffMapService(private val project: Project, private val scope: CoroutineScope) : Disposable, MapEvents {
    private class Open(
        val start: Start, val map: DiffMap, val changes: ChangeSet, var grouping: Grouping, var groups: List<MapGroup>,
        var options: ViewOptions, val branches: List<String>,
    ) {
        /** The last edit and the last change in Git that this map can know about. */
        var editsSeen = 0L
        var gitChangesSeen = 0L

        /** How far the project was loaded when the code was read. */
        var loaded = Loaded(LoadState.DONE, 0)

        /** The developer has done something here that would be lost if the map were drawn again. */
        var used = false

        /** What the AI tool said about a map that may not be complete. It is gone when the map is. */
        val unsaved = ExplanationStore(null)

        /** Something on it could not be found again. */
        var broken = false

        /** What is drawn. A step in the background changes [map], and its result arrives here when it is done. */
        var model: MapModel = map.model

        /** Only lies on top of the map, so that ending it brings back the same map. */
        var walking: Walking? = null

        /** With what the walk came across. */
        val shown: MapModel get() = walking?.let { model.with(it.walked) } ?: model
    }

    private val builder = MapBuilder(project)
    private val languages get() = languageNames()
    private val history = ArrayDeque<Open>()
    private var open: Open? = null
    private var requested: Start = Start.Changes(Scope.Uncommitted)
    private var work: Job? = null
    private var growing = false
    /** Looks up what the next press of a walk needs. Never runs beside other work on the map. */
    @Volatile private var ahead: Job? = null
    private var listener: DiffMapListener? = null
    private var message: String? = null
    private var grouped: MapModel? = null

    internal var projection: Projection? = null
        private set
    /** The last edit of each file, numbered in the order they came. Kept for as long as the project is open, since Back needs it. */
    private val edited = ConcurrentHashMap<VirtualFile, Long>()
    private val edits = AtomicLong()
    private var gitChanges = 0L

    /** The code changed after the map on screen was read. While another map is being read, it is not worth a warning. */
    val stale: Boolean
        get() {
            val open = open ?: return false
            if (busy && reading) return false
            return open.broken || open.start is Start.Changes && gitChanges > open.gitChangesSeen ||
                edited.any { (file, edit) -> edit > open.editsSeen && VfsUtilCore.isAncestor(open.changes.root, file, false) }
        }
    private val loading = ProjectLoading.of(project)

    /** Only languages with source folders and libraries need a build tool to tell them what belongs to the project. */
    private val Open.needsLoading get() = model.files.any { languageFor(it.path)?.inSourceFolders == true }
    private val Open.mayMissCalls get() = loaded.state != LoadState.DONE && needsLoading

    /** The project has been loaded since the code was read, so reading it again may find more. */
    private val Open.canBeCompleted get() = needsLoading && loading.loaded.value.let { it.state == LoadState.DONE && it != loaded }

    val loadNote: LoadNote?
        get() {
            val open = open?.takeIf { it.needsLoading } ?: return null
            val missing = open.mayMissCalls
            return when (loading.loaded.value.state) {
                LoadState.RUNNING ->
                    LoadNote(if (missing) "Project is still loading, so calls may be missing. $CHECK_WAITS" else "Project is loading again. The map may change.", false)
                LoadState.DONE -> if (!open.canBeCompleted) null else LoadNote(if (missing) "Project has loaded. Refresh to add the missing calls." else "Project was loaded again.", true)
                LoadState.FAILED ->
                    LoadNote("Loading the project failed or was cancelled, so " + if (missing) "calls may be missing. $CHECK_LEFT_OUT" else "the map may be out of date.", false)
                LoadState.NOT_LOADED ->
                    if (missing) LoadNote("Project is not loaded from its build files, so calls may be missing. $CHECK_LEFT_OUT", false) else null
            }
        }

    /** Explaining or comparing now would be about a map that is about to be completed. */
    internal val waitsForLoading get() = open?.mayMissCalls == true && loading.loaded.value.state.let { it == LoadState.RUNNING || it == LoadState.DONE }

    /** Draws the map again once the project has loaded, unless that would undo something the developer did. */
    private fun loadingChanged() {
        val open = open
        if (open != null && open.canBeCompleted && !open.used && !(busy && reading) && !explainingNow) refresh()
        listener?.stateChanged()
    }

    private var foundRepository = false
    private var reading = false
    private val settings = ExplainSettings.get()
    private val explanations = ExplanationStore(PathManager.getSystemDir().resolve("code-map/explanations/${project.locationHash}.json"))
    private val summaries = SummaryStore(PathManager.getSystemDir().resolve("code-map/explanations/${project.locationHash}-summaries.json"))
    private var explaining: Job? = null
    private val review = ReviewState.of(project)
    private var toReview = emptyMap<String, Reviewable>()

    internal val reviewables: Set<String> get() = toReview.keys

    /** Counts everything there is to review on this map, hidden or not. */
    internal var progress = ReviewProgress(0, 0, 0)
        private set

    /** The flows with the most left to look hard at, the best one to start with first. */
    internal val whereToStart: List<StartHere> get() = whereToStart(open?.model?.flows.orEmpty(), toReview.values.filter { it.lookHard && !review.log.isReviewed(it) }.map { it.id }.toSet())

    var explainNote: ExplainNote? = null
        private set

    /** Replaced in tests. */
    internal var connect: () -> Connection? = settings::connection
    internal var confirm: (Preview, Boolean) -> Boolean = { preview, first -> PreviewDialog(project, preview, first).showAndGet() }
    internal var tell: (text: String, link: HintLink?, at: RelativePoint) -> Unit = ::showHint
    internal var notify: (title: String, text: String) -> Unit = { title, text -> showNotification(project, title, text) }
    val start: Start get() = requested
    val busy get() = work?.isActive == true
    val canGoBack get() = history.isNotEmpty()
    val base get() = open?.changes?.base
    val branches get() = open?.branches.orEmpty()
    val options get() = open?.options ?: lastOptions
    val model get() = open?.model
    private var lastOptions = ViewOptions()
    var groupBy = GroupBy.PACKAGE
        set(value) {
            field = value
            val open = open ?: return
            open.used = true
            open.grouping = Grouping.of(open.model, value)
            open.groups = emptyList()
            redraw()
        }

    init {
        EditorFactory.getInstance().eventMulticaster.addDocumentListener(object : DocumentListener {
            override fun documentChanged(event: DocumentEvent) {
                FileDocumentManager.getInstance().getFile(event.document)?.let(::codeChanged)
            }
        }, this)
        val bus = project.messageBus.connect(this)
        bus.subscribe(VirtualFileManager.VFS_CHANGES, object : BulkFileListener {
            override fun after(events: List<VFileEvent>) =
                events.filter { it !is VFileContentChangeEvent || !it.isFromSave }.mapNotNull { it.file }.forEach(::codeChanged)
        })
        bus.subscribe(GitRepository.GIT_REPO_CHANGE, GitRepositoryChangeListener {
            onEdt {
                gitChanges++
                if (open == null) repositoryFound() else listener?.stateChanged()
            }
        })
        scope.launch { loading.loaded.collect { withContext(Dispatchers.EDT) { loadingChanged() } } }
        // The change above can arrive just before the repository is listed. This one comes after.
        bus.subscribe(VcsRepositoryManager.VCS_REPOSITORY_MAPPING_UPDATED, VcsRepositoryMappingListener { onEdt { repositoryFound() } })
    }

    /** The IDE may find the repository only after the window has opened, or while the first map is being read. */
    private fun repositoryFound() {
        if (open != null || listener == null) return
        // A map that is being read goes on, unless it turns out to have started too early.
        if (busy && reading) foundRepository = true else refresh()
    }

    fun attach(listener: DiffMapListener) {
        this.listener = listener
        projection?.let { listener.mapChanged(it, fresh = true) } ?: message?.let(listener::messageShown)
        if (projection == null && message == null && !busy) load(requested)
    }

    fun detach(listener: DiffMapListener) {
        if (this.listener === listener) this.listener = null
    }

    fun toolWindow(): ToolWindow? = ToolWindowManager.getInstance(project).getToolWindow(TOOL_WINDOW_ID)

    // Opening maps

    fun mapChanges(scope: Scope) {
        load(Start.Changes(scope))
        toolWindow()?.show()
    }

    /** Starts from the method at the caret, or offers the methods of the class the caret is in. */
    fun mapFromCaret() {
        val editor = FileEditorManager.getInstance(project).selectedTextEditor
        val file = editor?.let { FileDocumentManager.getInstance().getFile(it.document) }
        if (file == null || !builder.handles(file.path)) {
            say(if (languages.isEmpty()) NO_LANGUAGES else "Put the caret in a ${anyOf(languages)} method, then choose From caret again.")
            toolWindow()?.show()
            return
        }
        val offset = editor.caretModel.offset
        launchWork {
            val at = builder.startAt(file, offset)
            withContext(Dispatchers.EDT) {
                when (at) {
                    is CaretStart.Member -> openFrom(file, offset)
                    is CaretStart.Choose -> choose("Map from Which Method?", at.options.map { Choice(it.signature) { openFrom(file, it.offset) } })
                        .showInBestPositionFor(editor)
                    CaretStart.Nothing -> {
                        say("There is no ${anyOf(languages)} method at the caret.")
                        toolWindow()?.show()
                    }
                }
            }
        }
    }

    private fun openFrom(file: VirtualFile, offset: Int) {
        load(Start.Caret(file, offset))
        toolWindow()?.show()
    }

    /** Makes a method on the map the start of a new map. */
    fun startFrom(id: String) {
        val map = open?.map ?: return
        launchWork {
            val at = map.locate(id)
            withContext(Dispatchers.EDT) { if (at == null) notThere() else load(Start.Caret(at.file, at.offset)) }
        }
    }

    fun back() {
        endWalk()
        val previous = history.removeLastOrNull() ?: return
        work?.cancel()
        open = previous
        previous.used = true
        requested = previous.start
        redraw(fresh = true)
        previous.model.start?.let { listener?.select(it) }
    }

    /** Reads the code again and works out the groups again. What was collapsed stays collapsed. */
    fun refresh() {
        val current = open
        val start = requested
        if (current == null || start !is Start.Caret) return load(start, keep = current)
        launchWork {
            val at = current.map.locate(current.model.start!!)
            withContext(Dispatchers.EDT) { load(if (at == null) start else Start.Caret(at.file, at.offset), keep = current) }
        }
    }

    fun cancel() {
        work?.cancel()
        if (open == null) say("Cancelled.") else keepOpenMap()
        listener?.stateChanged()
    }

    /** Whatever was loading is given up, so the controls describe the map on screen again. */
    private fun keepOpenMap() {
        requested = open?.start ?: return
    }

    private fun load(start: Start, keep: Open? = null) {
        LOG.info("Map requested: ${if (start is Start.Changes) start.scope else "from caret"}")
        endWalk()
        requested = start
        reading = true
        val groupBy = groupBy
        val before = keep?.options ?: options.withFlow(null).copy(collapsed = emptySet(), classToggles = emptyMap(), since = null, unfolded = emptySet())
        if (open == null) say("Reading the code…")
        launchWork {
            explanations.load()
            summaries.load()
            // Saving can itself edit, such as removing spaces at the ends of lines. From here on, an edit may be missed by the reading.
            val (editsBefore, gitChangesBefore) = withContext(Dispatchers.EDT) {
                FileDocumentManager.getInstance().saveAllDocuments()
                edits.get() to gitChanges
            }
            val loadedBefore = loading.now()
            val started = System.nanoTime()
            val next = try {
                when (start) {
                    is Start.Changes -> openChanges(start, groupBy, before, keep?.model)
                    is Start.Caret -> openCaret(start, groupBy, before, keep?.model)
                }
            } catch (e: ChangesException) {
                withContext(Dispatchers.EDT) {
                    reading = false
                    say(e.message!!)
                    if (foundRepository) onEdt { refresh() }
                    foundRepository = false
                }
                return@launchWork
            }
            // Loading that began or ended meanwhile was only seen by some of the reading.
            next.loaded = loading.now().let { if (it == loadedBefore) it else Loaded(LoadState.RUNNING, loadedBefore.times) }
            LOG.info("Map read in ${(System.nanoTime() - started) / 1_000_000} ms: ${next.model.members.size} members, ${next.model.edges.size} arrows")
            val findFlows = withContext(Dispatchers.EDT) {
                if (next.model.files.isEmpty()) {
                    say(nothingToShow(start, next.changes))
                    return@withContext false
                }
                val replaced = open
                if (keep == null && replaced != null && replaced.start != start) remember(replaced)
                next.editsSeen = editsBefore
                // When the IDE finds the repository, that also arrives as a change.
                next.gitChangesSeen = if (foundRepository) gitChanges else gitChangesBefore
                next.used = keep?.used == true
                foundRepository = false
                reading = false
                open = next
                // What counts as changed since the last review is worked out again. With nothing left, the whole map is shown.
                if (next.options.since != null) next.options = next.options.copy(since = changedSince(next.model))
                redraw(fresh = true)
                next.model.start?.let { listener?.select(it) }
                // Steps the developer adds from here on wait for the flows instead of cancelling them.
                growing = true
                // From the caret this can take longer, so it waits until it is asked for.
                start is Start.Changes || next.options.flow != null
            }
            if (findFlows) searchFlows(next)
            // It may have ended while the code was being read.
            onEdt {
                loadingChanged()
                if (open === next) startAutomatically()
            }
        }
    }

    private suspend fun openChanges(start: Start.Changes, groupBy: GroupBy, options: ViewOptions, refreshed: MapModel?): Open {
        if (languages.isEmpty()) throw ChangesException(NO_LANGUAGES)
        val reader = GitChangeReader(project, repositoryRoot() ?: throw ChangesException("This project has no Git repository."))
        val changes = reader.read(start.scope, builder::handles)
        val branches = if (start.scope is Scope.Branch) reader.branches() else emptyList()
        return opened(start, builder.mapChanges(changes), changes, groupBy, options, refreshed, branches)
    }

    private suspend fun openCaret(start: Start.Caret, groupBy: GroupBy, options: ViewOptions, refreshed: MapModel?): Open {
        val root = repositoryRoot(start.file)
        val changes = if (root != null) GitChangeReader(project, root).read(Scope.Uncommitted, builder::handles)
        else ChangeSet(project.guessProjectDir() ?: start.file.parent, emptyList(), 0)
        return opened(start, builder.mapFromCaret(start.file, start.offset, changes), changes, groupBy, options, refreshed, emptyList())
    }

    private fun opened(
        start: Start, map: DiffMap, changes: ChangeSet, groupBy: GroupBy, options: ViewOptions, refreshed: MapModel?, branches: List<String>,
    ): Open {
        val kept = if (refreshed == null) options.copy(revealed = emptyMap(), asked = emptySet(), allArrows = false) else options
        val collapsed = if (refreshed == null) initiallyCollapsed(map.model, kept) else collapsedAfterRefresh(kept.collapsed, refreshed, map.model, kept)
        return Open(start, map, changes, Grouping.of(map.model, groupBy), emptyList(), kept.copy(collapsed = collapsed, absent = emptySet()), branches)
    }

    private fun nothingToShow(start: Start, changes: ChangeSet): String {
        val names = anyOf(languages)
        val what = when ((start as? Start.Changes)?.scope) {
            is Scope.Branch -> "No $names changes on this branch since it split from ${changes.base}."
            Scope.Staged -> "No $names changes are staged."
            else -> "No uncommitted $names changes."
        }
        return if (changes.otherFiles == 0) what else "$what Changed files that are not $names: ${changes.otherFiles}."
    }

    private fun gitRoots() = GitRepositoryManager.getInstance(project).repositories.map { it.root }

    private suspend fun repositoryRoot(near: VirtualFile? = null): VirtualFile? {
        val file = near ?: withContext(Dispatchers.EDT) { FileEditorManager.getInstance(project).selectedFiles.firstOrNull() }
        val roots = gitRoots()
        val around = roots.filter { file != null && VfsUtilCore.isAncestor(it, file, false) }.maxByOrNull { it.path.length }
        return around ?: roots.firstOrNull().takeIf { near == null }
    }

    /** Set when the project has more repositories than the one on the map. */
    fun otherRepositories(): Int = if (requested is Start.Changes) gitRoots().size - 1 else 0

    // Drawing

    fun change(update: (ViewOptions) -> ViewOptions) {
        val open = open
        lastOptions = update(options)
        if (open == null) return
        open.used = true
        open.options = lastOptions
        redraw()
    }

    private fun redraw(fresh: Boolean = false) {
        val open = open ?: return
        val walking = open.walking
        val model = open.grouping.apply(open.shown, open.groups)
        if (walking == null) open.groups = model.groups
        grouped = model
        lastOptions = open.options
        message = null
        toReview = reviewablesOf(model).associateBy { it.id }
        progress = review.log.progress(toReview.values)
        projection = project(model, open.options.copy(walk = walking?.onMap()), ::reviewed, ::explanationOf).also {
            unexplained = findUnexplained(model, it)
            listener?.mapChanged(it, fresh)
        }
        listener?.stateChanged()
    }

    /** Adds a step to the map in the background, then draws it with every file kept in place. [added] finds what the step is about on the map. */
    private fun grow(id: String, select: String? = null, added: (MapModel) -> Collection<String>, then: () -> Unit = {}, step: suspend (DiffMap) -> Unit) {
        val target = open ?: return
        target.used = true
        keepOpenMap()
        launchWork(growing = true) {
            step(target.map)
            val model = target.map.model
            withContext(Dispatchers.EDT) {
                val inFlow = target.showsOnlyFlow
                val new = target.newIn(model)
                target.model = model
                target.options = target.options.run {
                    // What is added inside a flow stays there, so that leaving it brings back the same map.
                    if (inFlow) copy(flowAdded = flowAdded + added(model), absent = absent + new)
                    else copy(absent = absent - added(model).toSet(), asked = asked + added(model) + id)
                }
                // What was asked for is shown, also when it is not part of the changes since the last review.
                target.options = target.options.run { copy(since = since?.plus(id)) }
                if (open !== target) return@withContext
                redraw()
                select?.let(::reveal)
                then()
            }
        }
    }

    // Walking through calls

    internal val walking: Walking? get() = open?.walking
    var followsInEditor = false
        private set
    /** The presses that are still being looked up. */
    private val walkSteps = mutableListOf<Job>()
    /** Set when a press takes so long that the window has to say so. */
    internal var lookingUp = false
        private set
    /** So that a step of a walk that has ended cannot bring it back. */
    private var walks = 0

    /** In a chosen flow, a walk from one of its methods keeps to them and to what was added there. */
    override fun walkFrom(id: String) {
        val target = open ?: return
        endWalk()
        val toggles = target.options.toggles
        val steps = target.model.flows.firstOrNull { it.id == target.options.flow }?.steps?.toSet()
        val inFlow = { it: String -> steps != null && it in steps || it in target.options.flowAdded }
        val within = inFlow.takeIf { steps != null && inFlow(id) }
        step(target) { show ->
            val walk = target.map.walkFrom(id, toggles::shows, within)
            if (walk == null) withContext(Dispatchers.EDT) { notThere() }
            else show(Walking(walk, listOf(target.map.walkedTo(walk.stop)), setOf(id))) {}
        }
    }

    fun walkNext() = press { next() }
    fun walkSkip() = press { skip() }
    fun walkOut() = press { out() }
    fun walkBack() = press { back() }
    fun walkTo(place: Int) = press { returnTo(place) }
    fun walkChoose(id: String) = press { choose(id) }

    override fun pressWalk(name: String, value: String?) {
        when (name) {
            "follow" -> followInEditor(!followsInEditor)
            "return" -> value?.toIntOrNull()?.let(::walkTo)
            "choose" -> value?.let(::walkChoose)
            else -> Press.entries.firstOrNull { it.name == name }?.run?.invoke(this)
        }
        listener?.stateChanged()
    }

    /** Presses wait for each other. One that comes after the walk has ended does nothing. */
    private fun press(move: suspend Walk.() -> Boolean) {
        val target = open ?: return
        val walk = target.walking?.walk ?: return
        step(target) { show ->
            walk.attempt { keep ->
                val before = withContext(Dispatchers.EDT) { target.walking?.takeIf { it.walk === walk } }
                if (before != null && move()) show(before.to(target.map.walkedTo(stop)), keep)
            }
        }
    }

    /** [work] shows where it led, and is told when that is on the screen. */
    private fun step(target: Open, work: suspend (show: suspend (Walking, shown: () -> Unit) -> Unit) -> Unit) {
        target.used = true
        keepOpenMap()
        val current = walks
        launchWork(growing = true, needsAhead = true) {
            val started = System.nanoTime()
            work { next, shown ->
                withContext(Dispatchers.EDT) {
                    if (open !== target || walks != current) return@withContext
                    shown()
                    target.walking = next
                    redraw()
                    listener?.select(next.stop.id)
                    if (followsInEditor) openStop()
                    LOG.info("Walk step: ${(System.nanoTime() - started) / 1_000_000} ms")
                    lookAhead(target, next.walk)
                }
            }
        }
        val job = this.work!!
        walkSteps += job
        job.invokeOnCompletion {
            onEdt {
                walkSteps -= job
                if (walkSteps.isEmpty()) showLookingUp(false)
            }
        }
        scope.launch(Dispatchers.EDT) {
            delay(PATIENCE)
            if (job in walkSteps) showLookingUp(true)
        }
    }

    private fun showLookingUp(on: Boolean) {
        if (lookingUp == on) return
        lookingUp = on
        listener?.stateChanged()
    }

    /** Looks up what the next press needs while the developer reads. Other work does not wait for it. */
    private fun lookAhead(target: Open, walk: Walk) {
        ahead = scope.launch {
            try {
                walk.lookAhead().forEach { target.map.walkedTo(it) }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                LOG.info("Nothing was looked up ahead", e) // The press itself tries again, and says what is wrong.
            }
        }
    }

    /** Gives up the presses that are still being looked up. The walk stays where it is. */
    fun cancelLookup() {
        walks++
        walkSteps.toList().forEach { it.cancel() }
        walkSteps.clear()
        ahead?.cancel()
        showLookingUp(false)
    }

    /** Takes off the map what only the walk brought there. */
    fun endWalk() {
        cancelLookup()
        val open = open ?: return
        if (open.walking == null) return
        open.walking = null
        redraw()
    }

    fun followInEditor(on: Boolean) {
        followsInEditor = on
        if (on) openStop()
    }

    /** Shows the call that led here, or the method itself at the start. */
    private fun openStop() {
        val stop = walking?.stop ?: return
        val from = stop.path.getOrNull(stop.path.size - 2)
        val line = stop.line?.takeIf { it > 0 }
        if (from == null || line == null) openCode(stop.id, focus = false) else openLine(from, line)
    }

    internal fun explanationOf(id: String): PictureExplanation? = projection?.picture?.members?.firstOrNull { it.id == id }?.explanation

    // Flows

    fun findEntryPoints() {
        val target = open ?: return
        launchWork(growing = true) { searchFlows(target) }
    }

    /** A flow that was chosen before a refresh stays chosen if it is still there. */
    private suspend fun searchFlows(target: Open) {
        val started = System.nanoTime()
        target.map.findFlows { target.loaded.state == LoadState.DONE && target.loaded == loading.loaded.value || !target.needsLoading }
        val chosen = withContext(Dispatchers.EDT) { target.options.flow }
        if (chosen != null) target.map.showFlow(chosen)
        val model = target.map.model
        LOG.info("Flows found in ${(System.nanoTime() - started) / 1_000_000} ms: ${model.flows.size}")
        withContext(Dispatchers.EDT) {
            target.options = target.options.run { copy(absent = absent + target.newIn(model)) }
            target.model = model
            if (model.flows.none { it.id == target.options.flow }) target.options = target.options.withFlow(null)
            if (open === target) redraw()
        }
    }

    /** Shows only a flow with its steps numbered, adding those that are missing. Null shows the whole map again, as it was. */
    fun chooseFlow(id: String?) {
        endWalk()
        if (id == null) return change { it.withFlow(null) }
        val target = open ?: return
        val steps = target.model.flows.firstOrNull { it.id == id }?.steps ?: return
        launchWork(growing = true) {
            target.map.showFlow(id)
            val model = target.map.model
            withContext(Dispatchers.EDT) {
                target.options = target.options.run { copy(absent = absent + target.newIn(model)) }
                target.model = model
                if (open !== target) return@withContext
                change { it.withFlow(id).openedFor(steps) }
                listener?.select(steps.first())
            }
        }
    }

    /** Off, a chosen flow is numbered on the whole map, and the rest is dimmed. */
    fun showOnlyFlow(on: Boolean) {
        endWalk()
        val steps = open?.run { model.flows.firstOrNull { it.id == options.flow } }?.steps.orEmpty()
        change { it.withFlow(it.flow).copy(onlyFlow = on).openedFor(steps) }
        steps.firstOrNull()?.let { listener?.select(it) }
    }

    /** On the whole map, opens the boxes that hide [steps]. */
    private fun ViewOptions.openedFor(steps: List<String>): ViewOptions {
        val open = open
        if (onlyFlow || open == null) return this
        val fileOf = open.grouping.apply(open.model, open.groups).fileOfAnchor()
        return copy(collapsed = collapsed - steps.mapNotNull { fileOf[it] }.flatMap { listOfNotNull(it.id, it.groupId) }.toSet())
    }

    /** What [next] has that is not on this map yet, also when a step that was given up had begun to add it. */
    private fun Open.newIn(next: MapModel): List<String> = next.members.map { it.id } - model.members.map { it.id }.toSet()

    private val Open.showsOnlyFlow get() = options.onlyFlow && model.flows.any { it.id == options.flow }

    /** Changes what is collapsed in the view that is open: the whole map, or only a flow. */
    private fun ViewOptions.collapsing(update: (Set<String>) -> Set<String>) =
        if (open?.showsOnlyFlow == true && flow != null) copy(flowCollapsed = update(flowCollapsed)) else copy(collapsed = update(collapsed))

    /** Whether [id], a member, a class or a file, is part of the flow that is shown on its own. */
    private fun isInFlow(id: String, model: MapModel): Boolean {
        val shown = model.flows.first { it.id == options.flow }.steps + options.flowAdded
        val fileOf = model.fileOfAnchor()
        val classOf = model.members.associate { it.id to it.classId }
        return shown.any { it == id || classOf[it] == id || fileOf[it]?.id == id }
    }

    /** Opens whatever hides [id], then centres it. A flow that it is not part of is left. */
    fun reveal(id: String) {
        val model = grouped ?: return
        val file = model.fileOfAnchor()[id] ?: model.files.firstOrNull { it.id == id } ?: return
        val member = model.members.firstOrNull { it.id == id }
        val leave = open?.showsOnlyFlow == true && !isInFlow(id, model)
        if (leave) change { it.withFlow(null) }
        change { options ->
            var next = options.collapsing { it - setOfNotNull(file.id.takeIf { it != id }, file.groupId) }
            if (open?.showsOnlyFlow != true) next = next.copy(absent = next.absent - id)
            if (file.test) next = next.copy(tests = true)
            if (next.since?.let { id !in around(model, it) } == true && projection?.picture?.members?.none { it.id == id } == true) next = next.copy(since = null)
            if (member?.status == Status.DELETED) next = next.copy(unfolded = next.unfolded + deletedRow(member.classId))
            if (member?.status == Status.EXISTING) next = next.copy(unfolded = next.unfolded + unchangedRow(member.classId))
            // What is only linked to hidden changes has to be asked for.
            val classOf = model.members.associate { it.id to it.classId }
            next = next.copy(asked = next.asked + projection?.leftOut.orEmpty().filter { it == id || classOf[it] == id })
            if (member != null) {
                val own = next.togglesOf(member.classId)
                if (!own.shows(member.kind)) next = next.copy(classToggles = next.classToggles + (member.classId to own.with(member.kind)))
            }
            if (projection?.picture?.members?.none { it.id == id } == true) next = next.copy(unchangedMethods = true)
            next
        }
        listener?.select(id)
    }

    /** Everything on the map whose name contains [text], hidden or not. */
    fun find(text: String): List<String> {
        val model = grouped ?: return emptyList()
        if (text.isBlank()) return emptyList()
        fun matches(name: String) = name.contains(text.trim(), ignoreCase = true)
        // What only came onto the map for a flow can be found in that flow.
        val absent = options.absent - model.flows.firstOrNull { it.id == options.flow }?.steps.orEmpty().toSet() - options.flowAdded
        return model.members.filter { it.id !in absent && matches(it.signature.substringBefore('(').substringBefore(':')) }.map { it.id } +
            model.classes.filter { matches(it.name) }.map { it.id }
    }

    // What the developer does on the map

    override fun used() {
        open?.used = true
    }

    override fun toggle(id: String) = change { options ->
        fun Set<String>.flipped() = if (id in this) this - id else this + id
        if (isRow(id)) options.copy(unfolded = options.unfolded.flipped()) else options.collapsing { it.flipped() }
    }
    override fun showCallers(id: String, at: RelativePoint) {
        val before = drawnAround(id, callers = true)
        grow(id, added = { it.callersOf(id) }, then = { tellAbout(id, true, before, at) }) { it.addCallers(id) }
    }
    override fun showCallees(id: String, at: RelativePoint) {
        val before = drawnAround(id, callers = false)
        grow(id, added = { it.calledBy(id) }, then = { tellAbout(id, false, before, at) }) { it.addCallees(id) }
    }

    /** What is drawn next to [id]. What was folded and now is not counts as new. */
    private fun drawnAround(id: String, callers: Boolean): Set<String> {
        val open = projection?.picture?.members.orEmpty().map { it.id }.toSet()
        return projection?.arrows.orEmpty().values.flatten().filter { (if (callers) it.to else it.from) == id }
            .map { if (callers) it.from else it.to }.map { if (it in open) "$it shown" else it }.toSet()
    }

    /** Shows the kinds of members that have hidden changes in a class, in that class only. */
    override fun showHiddenChanges(classId: String) {
        val model = open?.model ?: return
        change { options ->
            val now = options.togglesOf(classId)
            val hidden = model.members.filter { it.classId == classId && it.status != Status.EXISTING && !now.shows(it.kind) }.map { it.kind }.distinct()
            options.copy(classToggles = options.classToggles + (classId to hidden.fold(now) { toggles, kind -> toggles.with(kind) }))
        }
    }

    internal fun hiddenChanges(classId: String): Boolean = projection?.picture?.classes?.any { it.id == classId && it.notes.isNotEmpty() } == true
    internal fun rowOf(id: String) = projection?.picture?.members?.firstOrNull { it.id == id && it.folded != null }

    internal fun hiddenAround(id: String, callers: Boolean): PictureHidden? =
        projection?.picture?.members?.firstOrNull { it.id == id }?.let { if (callers) it.hiddenCallers else it.hiddenCallees }

    override fun toggleHidden(id: String, callers: Boolean) {
        val around = Around(id, callers)
        val hidden = projection?.hidden?.get(around).orEmpty()
        fun Map<Around, Set<String>>.changed() = if (hidden.isEmpty()) this - around else this + (around to get(around).orEmpty() + hidden)
        change { if (open?.showsOnlyFlow == true) it.copy(flowRevealed = it.flowRevealed.changed()) else it.copy(revealed = it.revealed.changed()) }
    }

    /** After a step that put nothing new on the screen, says why. */
    private fun tellAbout(id: String, callers: Boolean, before: Set<String>, at: RelativePoint) {
        val model = open?.model ?: return
        if ((drawnAround(id, callers) - before).isNotEmpty()) return
        val hidden = hiddenAround(id, callers)?.takeIf { !it.shown }
        val none = if (callers) model.callersOf(id).isEmpty() else model.calledBy(id).isEmpty()
        val text = when {
            hidden != null -> "${hidden.text}."
            !none -> if (callers) "Everything that calls it is already on the map." else "Everything it calls is already on the map."
            callers -> "Nothing in this project calls it."
            else -> {
                val others = listOfNotNull(
                    model.members.firstOrNull { it.id == id }?.libraryCalls?.size?.takeIf { it > 0 }?.let { count(it, "library call") },
                    model.unresolved.count { it.from == id }.takeIf { it > 0 }?.let { count(it, "unresolved call") },
                )
                "No calls to code in this project" + (if (others.isEmpty()) "" else ", only ${others.joinToString(" and ")}") + "."
            }
        }
        val loading = if (none && open?.mayMissCalls == true) " Some may be missing, because the project was not fully loaded." else ""
        tell(text + loading, hidden?.let { HintLink(if (it.label.startsWith("1 ")) "Show it" else "Show them") { toggleHidden(id, callers) } }, at)
    }
    override fun showImplementations(id: String) = grow(id, added = { it.calledBy(id) }) { it.addImplementations(id) }

    private fun MapModel.callersOf(id: String) = edges.filter { it.to == id }.map { it.from }
    private fun MapModel.calledBy(id: String) = edges.filter { it.from == id }.map { it.to }

    /** Whether the map offers to add these, also when they are known but not part of the flow that is shown. */
    internal fun offersCallers(id: String) = projection?.picture?.members?.any { it.id == id && it.moreCallers } == true
    internal fun offersCallees(id: String) = projection?.picture?.members?.any { it.id == id && it.moreCallees } == true

    /** Whether code opens in the IDE's diff instead of the file. Kept for every project, because it is a way of working. */
    var opensInDiff: Boolean
        get() = PropertiesComponent.getInstance().getBoolean(OPEN_IN_DIFF)
        set(value) = PropertiesComponent.getInstance().setValue(OPEN_IN_DIFF, value)

    /** Only what is in the change has two versions. A map from the caret is about the code as it is. */
    private fun goesToDiff(id: String) = opensInDiff && open?.start is Start.Changes && differenceFile(id) != null

    override fun open(id: String, focus: Boolean) {
        if (!goesToDiff(id)) return openCode(id, focus)
        used()
        showDifference(id, replace = true)
    }

    /** Opens the file itself, whatever was chosen for the map. */
    fun openCode(id: String, focus: Boolean) {
        val map = open?.map ?: return
        val model = open?.model ?: return
        used()
        val gone = model.members.firstOrNull { it.id == id }?.status == Status.DELETED ||
            model.classes.firstOrNull { it.id == id }?.status == Status.DELETED || model.files.firstOrNull { it.id == id }?.status == Status.DELETED
        if (gone) return showDifference(id)
        // Opening code must not cancel analysis that is running, so this is not `work`.
        scope.launch {
            val at = map.locate(id)
            withContext(Dispatchers.EDT) { if (at == null) notThere() else navigate(OpenFileDescriptor(project, at.file, at.offset), focus) }
        }
    }

    private val lineMark = LineMark(this)

    /** Opens the code and colours its line. The keyboard can stay on the map, so the caret alone is easy to miss. */
    private fun navigate(to: OpenFileDescriptor, focus: Boolean) {
        shrink()
        val editor = FileEditorManager.getInstance(project).openTextEditor(to, focus) ?: return to.navigate(focus)
        val line = if (to.offset >= 0) editor.document.getLineNumber(to.offset.coerceAtMost(editor.document.textLength)) else to.line
        editor.scrollingModel.scrollToCaret(ScrollType.CENTER)
        lineMark.show(editor, line)
    }

    private fun openCall(edge: MapEdge, line: Int?) {
        if (line == null) open(edge.to, focus = false) else if (goesToDiff(edge.from)) showDifference(edge.from, line - 1, replace = true) else openLine(edge.from, line)
    }

    /** A line of the file that [id] is in. */
    private fun openLine(id: String, line: Int) {
        val map = open?.map ?: return
        scope.launch {
            val at = map.locate(id)
            withContext(Dispatchers.EDT) { if (at == null) notThere() else navigate(OpenFileDescriptor(project, at.file, line - 1, 0), focus = false) }
        }
    }

    override fun openArrow(id: String, at: RelativePoint) {
        val calls = projection?.run { arrows[id] ?: betweenGroups[id] } ?: return id.removePrefix("callers ").let { if (it != id) listCallers(it, at) }
        val sites = calls.flatMap { edge ->
            val lines: List<Int?> = edge.callSites.map { it.line }.distinct().ifEmpty { listOf(null) }
            lines.map { line -> Choice("${nameOf(edge.from)} ${edge.kind.name.lowercase()} ${nameOf(edge.to)}" + line?.let { ", line $it" }.orEmpty()) { openCall(edge, line) } }
        }
        if (sites.size == 1) sites.single().run() else choose("Calls", sites).show(at)
    }

    override fun listUnresolved(id: String, at: RelativePoint) {
        val calls = open?.model?.unresolved.orEmpty().filter { it.from == id }
        choose("Calls That Could Not Be Followed", calls.map { call ->
            Choice("${call.text}, line ${call.line}") {
                val map = open?.map ?: return@Choice
                scope.launch {
                    val location = map.locate(id)
                    withContext(Dispatchers.EDT) {
                        if (location == null) notThere() else navigate(OpenFileDescriptor(project, location.file, call.line - 1, 0), focus = false)
                    }
                }
            }
        }).show(at)
    }

    override fun listCallers(id: String, at: RelativePoint) {
        val map = open?.map ?: return
        launchWork {
            val callers = map.listCallers(id)
            withContext(Dispatchers.EDT) {
                choose("Add a Caller to the Map", callers.map { caller -> Choice(caller.label) { grow(id, select = caller.id, added = { listOf(caller.id) }) { it.addCaller(id, caller.id) } } }).show(at)
            }
        }
    }

    override fun openMenu(id: String, at: RelativePoint) {
        if (isRow(id)) showRowMenu(this, id, at) else showMapMenu(this, id, at)
    }

    override fun openMapMenu(at: RelativePoint) = showEmptyMenu(this, at)

    internal fun member(id: String): MapMember? = open?.shown?.members?.firstOrNull { it.id == id }
    internal fun isClass(id: String) = open?.shown?.classes.orEmpty().any { it.id == id }
    internal fun hasDifference(id: String) = differenceFile(id) != null
    internal fun setClassToggles(classId: String, toggles: Toggles?) =
        change { it.copy(classToggles = if (toggles == null) it.classToggles - classId else it.classToggles + (classId to toggles)) }

    internal fun nameOf(id: String): String = open?.shown?.let { nameOf(id, it) } ?: id

    private fun nameOf(id: String, model: MapModel): String {
        val member = model.members.firstOrNull { it.id == id }
        val cls = model.classes.firstOrNull { it.id == (member?.classId ?: id) }?.name.orEmpty()
        return if (member == null) cls else "$cls.${member.label()}"
    }

    // Reviewing

    /** Whether the code of [id], as it is on the map, was ticked. Null when it needs no review. */
    internal fun reviewed(id: String): Boolean? = toReview[id]?.let(review.log::isReviewed)

    override fun toggleReviewed(id: String) {
        val what = toReview[id] ?: return
        used()
        review.log.setReviewed(what, toReview.values, !review.log.isReviewed(what))
        redraw()
    }

    /** Goes round everything that is not ticked, starting with what needs a hard look, and opens its code, or what was deleted. */
    fun nextToReview() {
        val left = toReview.values.filter { !review.log.isReviewed(it) }.sortedByDescending { it.lookHard }
        if (left.isEmpty()) return
        val next = left[(left.indexOfFirst { it.id == lastNext } + 1) % left.size].id
        lastNext = next
        reveal(next)
        open(next, focus = false)
    }

    private var lastNext: String? = null

    private fun changedSince(model: MapModel): Set<String>? {
        val all = reviewablesOf(model)
        return if (review.log.hasStarted(all)) review.log.changedSince(all).map { it.id }.toSet().ifEmpty { null } else null
    }

    internal val hasChangedSince get() = open?.let { changedSince(it.model) } != null

    /** What is shown stays the same while ticking. It is only worked out again on a refresh. */
    fun showSinceLastReview(on: Boolean) = change { it.copy(since = if (on) open?.let { open -> changedSince(open.model) } else null) }

    // Explanations

    val explanationsOn get() = connect() != null && settings.isOn(project)
    val explainingNow get() = explaining?.isActive == true

    private fun explanationOf(what: Explainable): Found? = if (explanationsOn) keptOf(what) else null
    private fun keptOf(what: Explainable): Found? = open?.unsaved?.find(what.id, what.hash) ?: explanations.find(what.id, what.hash)

    /** What the current view shows that has no explanation of its current code: its methods, the calls between them, and the chosen flow. */
    internal class Unexplained(val methods: List<MapMember>, val connections: List<MapEdge>, val flow: MapFlow?, val leftOut: Int = 0) {
        val isEmpty get() = methods.isEmpty() && connections.isEmpty() && flow == null
        fun only(ids: Set<String>) = Unexplained(methods.filter { it.id in ids }, connections.filter { it.connectionId() in ids }, flow?.takeIf { it.id in ids })
        fun without(ids: Set<String>) = Unexplained(methods.filter { it.id !in ids }, connections.filter { it.connectionId() !in ids }, flow?.takeIf { it.id !in ids })
        override fun toString() = listOfNotNull(
            methods.size.takeIf { it > 0 }?.let { count(it, "method") }, connections.size.takeIf { it > 0 }?.let { count(it, "connection") },
            flow?.let { "the flow ${it.label}" },
        ).joinToString(", ")
    }

    internal var unexplained = Unexplained(emptyList(), emptyList(), null)
        private set

    /** What could not be sent. Asking again before the code or the settings change would end the same way. */
    private val leftOut = mutableSetOf<Explainable>()

    private fun findUnexplained(model: MapModel, projection: Projection): Unexplained {
        val members = model.members.associateBy { it.id }
        val picture = projection.picture
        val flow = model.flows.firstOrNull { it.id == options.flow }
        val left = mutableSetOf<Explainable>()
        fun open(what: Explainable) = if (what in leftOut) false.also { left += what } else explanationOf(what)?.outOfDate != false
        return Unexplained(
            // What is dimmed is not part of the view.
            picture.members.filter { flow == null || picture.flow?.only == true || it.id in flow.steps }.mapNotNull { members[it.id] }.filter { it.canBeExplained() && open(it.explainable()) },
            picture.edges.filter { it.id in projection.arrows && (picture.flow == null || picture.flow.only || it.id in picture.flow.edges) }
                .filter { it.from in members && it.to in members }
                .flatMap { projection.arrows.getValue(it.id) }.filter { edge -> edge.explainable(members)?.let(::open) == true }.distinctBy { it.connectionId() },
            flow?.takeIf { open(it.explainable()) },
            left.size,
        )
    }

    internal val offersInMenus get() = settings.state.offer
    val offersExplanations get() = settings.offers(project)

    /** What the bulbs on the map say. Nothing while they could not be used. */
    internal val offer: Offer? get() =
        if (!offersExplanations || explainingNow || waitsForLoading || open == null) null
        else unexplained.methods.map { it.id }.toSet().takeIf { it.isNotEmpty() }?.let { Offer(explainText(), it) }

    /** `Explain 14 methods in view`, with the arrows and the flow when they would be explained too. */
    internal fun explainText() = if (unexplained.isEmpty) "Explain This View" else "Explain $unexplained in view"

    /** Why the view cannot be explained now, or null. */
    internal fun whyNotView(): String? = whyNotNow() ?: if (!unexplained.isEmpty) null
        else "Everything in this view that can be explained is explained" + if (unexplained.leftOut > 0) ". ${unexplained.leftOut} left out." else ""

    internal fun whyNotMethod(id: String): String? {
        val member = member(id)?.takeIf { it.canBeExplained() } ?: return "Only the code of a method can be explained"
        return whyNotNow() ?: when {
            member.explainable() in leftOut -> "This method was left out, because it may not be sent or is too long"
            explanationOf(member.explainable())?.outOfDate == false -> "This method is explained"
            else -> null
        }
    }

    private fun whyNotNow() = when {
        open == null -> "There is no map to explain"
        explainingNow -> "Waiting for the AI tool"
        waitsForLoading -> "Waits until the project has loaded and the map is complete"
        else -> null
    }

    /** Explains what [unexplained] holds: the view as it is now, with its scope, flow and toggles. */
    override fun explainView() = explain(unexplained)

    /** Explains one method, without the calls around it. */
    fun explainOnly(id: String) {
        if (whyNotMethod(id) == null) explain(Unexplained(listOf(member(id)!!), emptyList(), null))
    }

    private fun explain(wanted: Unexplained) {
        val target = open ?: return
        val connection = connect() ?: return openSettings()
        if (wanted.isEmpty || explainingNow || waitsForLoading) return
        used()
        val excludes = settings.excludes
        // With what a walk brought there, because that is in view too.
        val model = target.shown
        askTool("The code was not explained") {
            val prepared = prepared(target, model, wanted, excludes)
            val sent = wanted.without(prepared.skipped.map { it.id }.toSet())
            explain(target, wanted, prepared, connection, explainer(connection, "Explaining with ${connection.provider.name}", "Explaining $sent…", settings.state.alwaysShow))
        }
    }

    /** Reads the code of what is [wanted]. */
    private suspend fun prepared(target: Open, model: MapModel, wanted: Unexplained, excludes: Excludes): Prepared {
        val members = model.members.associateBy { it.id }
        val fileOf = model.fileOfAnchor()
        // A connection is explained from the code of its caller, and a flow from that of its steps.
        val needed = (wanted.flow?.steps.orEmpty().filter { members[it]?.status != Status.DELETED } + wanted.methods.map { it.id } + wanted.connections.map { it.from }).distinct()
        // One read for each, so none holds up typing.
        val sources = needed.associateWith { target.map.sourceOf(it) }
        if (null in sources.values) throw ExplanationException("The code has changed since this map was drawn. Refresh it, then ask again.")
        val methods = sources.map { (id, source) ->
            val connections = wanted.connections.filter { it.from == id }.map { edge ->
                val text = listOfNotNull("${nameOf(edge.from, model)} calls ${nameOf(edge.to, model)}", edge.context?.let { "inside $it" }).joinToString(", ")
                val what = edge.explainable(members)!!
                ConnectionSource(what.id, fileOf.getValue(edge.to).path, what.hash, text)
            }
            source!!.toMethod(id, wanted.methods.any { it.id == id }, connections)
        }
        val prepared = prepare(methods, wanted.flow?.let { source(it, model, sources) }, excludes)
        withContext(Dispatchers.EDT) { leaveOut(wanted, members, prepared.skipped) }
        return prepared
    }

    /** [over] counts what was left to the developer. */
    private suspend fun explain(target: Open, wanted: Unexplained, prepared: Prepared, connection: Connection, explainer: Explainer, over: Int = 0) {
        val keep = if (target.mayMissCalls) target.unsaved else explanations
        val done = mutableSetOf<String>()
        val outcome = explainer.explain(connection, prepared) { found ->
            keep.add(found)
            done += found.keys
            withContext(Dispatchers.EDT) { redraw() }
        }
        if (outcome != null) withContext(Dispatchers.EDT) { say(outcome, wanted.only(done), over) }
    }

    /** One request at a time, whatever it is for. [title] says what did not happen when it fails. */
    private fun askTool(title: String, action: suspend () -> Unit) {
        note(null)
        explaining = scope.launch {
            val end = try {
                action()
                null
            } catch (e: ExplanationException) {
                e.message!!
            }
            withContext(Dispatchers.EDT) { if (end == null) note(null) else fail(title, end) }
        }.also { job ->
            job.invokeOnCompletion { error ->
                onEdt { toolFinished(stopped = error is CancellationException) }
                if (error == null || error is CancellationException) onEdt { listener?.stateChanged() }
                else {
                    LOG.error("The AI tool could not be asked", error)
                    val what = error.message?.trim()?.trimEnd('.')?.ifEmpty { null } ?: error.javaClass.simpleName
                    onEdt { fail(title, "$title, because of an error in DiffMap: $what. Help > Show Log has the details.") }
                }
            }
        }
        listener?.stateChanged()
    }

    /** What the AI tool is doing, from the moment something is sent. */
    internal var working: String? = null
        private set

    private suspend fun work(text: String?) = withContext(NonCancellable + Dispatchers.EDT) {
        working = text
        listener?.stateChanged()
    }

    private fun explainer(connection: Connection, title: String, doing: String, always: Boolean, automatic: Consent? = null): Explainer {
        val consent = automatic ?: settings.consentOf(project)
        val first = !consent.givenTo(connection)
        return Explainer(consent, always, during = { ask ->
            work(doing)
            try {
                withBackgroundProgress(project, title, true) { ask() }
            } finally {
                work(null)
            }
        }) { preview ->
            // What starts by itself was agreed to before, or is not sent.
            automatic == null && withContext(Dispatchers.EDT) { confirm(preview, first) }
        }
    }

    // Comparing with the task

    /** Replaced in tests. Null when the developer changed their mind. */
    internal var askTask: (before: String, tool: String) -> String? = { before, tool -> TaskDialog(project, before, tool).run { if (showAndGet()) task else null } }
    internal var showTaskResult: (TaskResult) -> Unit = ::showPopup

    /** Kept until the IDE closes, and never saved. */
    private var task = ""
    internal var taskResult: TaskResult? = null
        private set
    private var taskPopup: JBPopup? = null
    val canCompare get() = open != null && progress.total > 0 && !busy && !stale && !explainingNow && !waitsForLoading

    /** Asks for the task, then what differs between it and the whole change, whatever part of that is in view. */
    fun compareWithTask() {
        val target = open ?: return
        if (!canCompare) return
        val connection = connect() ?: return openSettings()
        task = askTask(task, connection.provider.name) ?: return
        val task = task
        val model = target.model
        val changed = toReview.values.toSet()
        val excludes = settings.excludes
        askTool("The task was not compared") {
            val files = changedFiles(target, changed)
            val prepared = prepareComparison(task, files, excludes)
            // What was allowed before was about explaining methods, so this is always shown first.
            val compared = explainer(connection, "Comparing the task with ${connection.provider.name}", "Comparing the change with its task…", always = true).compare(connection, prepared) ?: return@askTool
            withContext(Dispatchers.EDT) {
                val names = compared.foundNotAsked.associate { it.id to nameOf(it.id, model) }
                val result = TaskResult(compared, names, target.changes.otherFiles, changed)
                taskResult = result
                notify("The task was compared", summaryOf(compared) + " These are questions to check.")
                if (isWindowOpen(project)) showTaskResult(result)
            }
        }
    }

    /** The lines of the whole change that differ, with their secrets hidden. Tests come last, so they are left out first when there is too much. */
    private suspend fun changedFiles(target: Open, changed: Collection<Reviewable>): List<ChangedFile> {
        val model = target.model
        val fileOf = model.fileOfAnchor()
        val statuses = model.members.associate { it.id to it.status } + model.classes.associate { it.id to it.status }
        val changes = changed.groupBy({ fileOf.getValue(it.id).path }) { it.id }
        return target.changes.files.map { change ->
            val now = when (val version = change.new) {
                null -> ""
                is Version.Text -> version.text
                Version.Working -> textOf(target.changes.root, change.newPath)
            }
            // Hidden before the lines are cut out, because a secret can run over several.
            val (before, after) = mask(change.old?.text.orEmpty()) to mask(now)
            val lines = changedLines(before.text, after.text)
            val status = fileStatus(change)
            val ids = changes[change.newPath].orEmpty().associateWith { statuses.getValue(it).name.lowercase() }
            ChangedFile(change.newPath, status, lines, if (before.count + after.count > 0) countMasks(lines) else 0, ids, change.oldPath)
        }.filter { it.lines.isNotEmpty() }.sortedBy { file -> fileOf.values.any { it.path == file.path && it.test } }
    }

    private fun fileStatus(change: FileChange) = if (change.old == null) "new" else if (change.new == null) "deleted" else "changed"

    private suspend fun textOf(root: VirtualFile, path: String): String = readAction {
        root.findFileByRelativePath(path)?.let { FileDocumentManager.getInstance().getDocument(it) }?.text
    } ?: throw ExplanationException("The code has changed since this map was drawn. Refresh it, then ask again.")

    fun showLastComparison() {
        taskResult?.let(showTaskResult)
    }

    internal fun isOutOfDate(result: TaskResult) = stale || toReview.values.toSet() != result.change

    private fun showPopup(result: TaskResult) {
        taskPopup?.cancel()
        val popup = createTaskPopup(result, isOutOfDate(result)) { id ->
            if (id in options.absent || grouped?.fileOfAnchor()?.containsKey(id) != true) return@createTaskPopup
            reveal(id)
            open(id, focus = false)
        }
        taskPopup = popup
        Disposer.register(this, popup)
        toolWindow()?.component?.let(popup::showInCenterOf)
    }

    // A summary of the whole change

    internal var showSummary: (SummaryView) -> Unit = ::showPopup
    private var summaryPopup: JBPopup? = null

    /** What the current choice of changes is called when its summary is kept. Null for a map from the caret. */
    private fun summaryKey(open: Open): String? {
        val what = when (val scope = (open.start as? Start.Changes)?.scope) {
            null -> return null
            Scope.Uncommitted -> "uncommitted"
            Scope.Staged -> "staged"
            is Scope.Branch -> "branch ${open.changes.branch} since ${open.changes.base}" + if (scope.includeUncommitted) ", with uncommitted" else ""
        }
        return "${open.changes.root.path} $what"
    }

    /** The same for the same code, whether that is committed or not. */
    private fun hashOf(changed: Collection<Reviewable>) = MessageDigest.getInstance("SHA-256")
        .digest(changed.map { "${it.id} ${it.hash}" }.sorted().joinToString("\n").toByteArray()).joinToString("") { "%02x".format(it) }

    /** The kept summary of these changes. One that is out of date and shares no code with them was about something else. */
    internal fun summary(): SummaryView? = if (explanationsOn) keptSummary() else null

    private fun keptSummary(): SummaryView? {
        val kept = open?.let(::summaryKey)?.let(summaries::find) ?: return null
        val same = kept.hash == hashOf(toReview.values)
        return if (same || kept.items.any { item -> item.ids.any { it in toReview } }) SummaryView(kept, outOfDate = stale || !same) else null
    }

    /** Why the change cannot be summed up now, or null. */
    internal fun whyNotSummary(): String? = when {
        open?.start is Start.Caret -> "Only a map of changes can be summarised"
        busy -> "Waits until the map is drawn"
        else -> whyNotNow() ?: when {
            stale -> "The code has changed. Refresh the map first"
            progress.total == 0 -> "Nothing on this map has changed"
            else -> null
        }
    }

    /** Shows the kept summary, or asks for one. */
    fun openSummary() {
        val kept = summary() ?: return summarise()
        showSummary(kept)
    }

    /** Asks what the whole change did, whatever part of it is in view. */
    fun summarise() {
        whyNotSummary()?.let { return note(ExplainNote("$it.")) }
        val target = open ?: return
        val key = summaryKey(target) ?: return
        val connection = connect() ?: return openSettings()
        val changed = toReview.values.toList()
        val excludes = settings.excludes
        used()
        askTool("The change was not summarised") {
            val prepared = prepareSummary(changedFiles(target, changed), target.changes.commits, excludes)
            // What was allowed before was about explaining methods, so this is always shown first.
            val made = summarise(target, key, changed, prepared, connection, summariser(connection)) ?: return@askTool
            withContext(Dispatchers.EDT) {
                // Another map may have been opened meanwhile.
                val here = open?.let(::summaryKey) == key
                if (here && isWindowOpen(project)) summary()?.let(showSummary) else notify("The summary is ready", made.overview)
            }
        }
    }

    private fun summariser(connection: Connection, automatic: Consent? = null) =
        explainer(connection, "Summarising with ${connection.provider.name}", "Summarising the change…", always = automatic == null, automatic)

    private suspend fun summarise(target: Open, key: String, changed: List<Reviewable>, prepared: PreparedSummary, connection: Connection, explainer: Explainer): Summary? {
        val model = target.model
        val said = explainer.summarise(connection, prepared) ?: return null
        val names = said.items.flatMap { it.ids }.distinct().associateWith { nameOf(it, model) }
        val made = Summary(hashOf(changed), connection.provider.name, said.overview, said.items, names, notSeen(prepared.skipped, target.changes.otherFiles, said.rejected))
        withContext(Dispatchers.IO) { summaries.add(key, made) }
        withContext(Dispatchers.EDT) { listener?.stateChanged() }
        return made
    }

    // Starting by itself

    /** Replaced in tests. */
    internal var confirmAutomatic: (Preview, Set<Automatic>) -> Boolean = { preview, kinds -> PreviewDialog(project, preview, first = false, kinds).showAndGet() }

    internal var automaticLimit = MAX_AUTOMATIC

    /** What this map would start by itself, once the developer has agreed to it. */
    private var unasked = emptySet<Automatic>()

    /** The changes that something was started for by itself and is running now. */
    private var automaticFor: String? = null

    /** Those for which the developer stopped it. */
    private val stoppedFor = mutableSetOf<String>()

    /** A map was opened while the tool was at work on something else. */
    private var startsLater = false

    internal val isAutomatic get() = settings.isAutomatic(project)

    internal val automaticQuestion: String?
        get() {
            val kinds = (unasked intersect settings.automaticIn(project)).ifEmpty { return null }
            val tool = connect()?.provider?.name?.takeIf { !explainingNow } ?: return null
            val what = kinds.joinToString(" and ") { if (it == Automatic.SUMMARY) "summarise changes" else "explain changed methods" }
            return "Let $tool $what automatically?"
        }

    /** The changed methods in view that were never explained, up to the limit, and how many more there are. */
    private fun automaticMethods(target: Open): kotlin.Pair<Unexplained, Int> {
        val members = target.model.members.associateBy { it.id }
        val inView = projection?.picture?.members.orEmpty().mapNotNull { members[it.id] }.filter { it.status != Status.EXISTING && it.canBeExplained() }
        val (known, new) = inView.partition { keptOf(it.explainable()) != null }
        val open = new.filter { it.explainable() !in leftOut }.sortedByDescending { toReview[it.id]?.lookHard == true }
        // What has an explanation counts too, so that refreshing does not go past the limit.
        val chosen = open.take((automaticLimit - known.size).coerceAtLeast(0))
        return Unexplained(chosen, emptyList(), null) to open.size - chosen.size
    }

    /** Asks for what is missing on a map of changes that was just drawn, as far as the developer agreed to that. */
    private fun startAutomatically() {
        unasked = emptySet()
        val target = open ?: return
        val connection = connect() ?: return
        val wanted = settings.automaticIn(project)
        val key = summaryKey(target)
        if (wanted.isEmpty() || key == null || key in stoppedFor || busy && reading || waitsForLoading || stale) return
        if (explainingNow) {
            startsLater = true
            return
        }
        val missing = wanted.filter { if (it == Automatic.SUMMARY) progress.total > 0 && keptSummary() == null else !automaticMethods(target).first.isEmpty }.toSet()
        val (agreed, open) = missing.partition { settings.automaticConsentOf(project, setOf(it)).givenTo(connection) }
        unasked = open.toSet()
        if (agreed.isEmpty()) listener?.stateChanged() else startAutomatically(target, key, connection, agreed.toSet(), ask = false)
    }

    /** From the bar above the map: shows what would be sent now, and asks whether to go on doing this. */
    fun agreeToAutomatic() {
        val target = open ?: return
        val key = summaryKey(target) ?: return
        val connection = connect() ?: return openSettings()
        whyNotSummary()?.let { return note(ExplainNote("$it.")) }
        val kinds = unasked intersect settings.automaticIn(project)
        if (kinds.isNotEmpty()) startAutomatically(target, key, connection, kinds, ask = true)
    }

    fun stopAutomatic() {
        if (automaticFor != null) stopExplaining()
        settings.stopAutomatic(project)
        listener?.stateChanged()
    }

    private fun startAutomatically(target: Open, key: String, connection: Connection, kinds: Set<Automatic>, ask: Boolean) {
        val changed = toReview.values.toList()
        val (methods, over) = automaticMethods(target)
        val model = target.model
        val excludes = settings.excludes
        automaticFor = key
        askTool("The AI tool could not be started automatically") {
            // What may not be sent at all is no error here, because nobody asked for it.
            val summary = if (Automatic.SUMMARY in kinds) prepareSummary(changedFiles(target, changed), target.changes.commits, excludes).takeIf { it.ids.isNotEmpty() } else null
            val code = if (Automatic.METHODS in kinds && !methods.isEmpty) prepared(target, model, methods, excludes).takeIf { it.batches.isNotEmpty() } else null
            // Only what is shown is agreed to.
            val shown = setOfNotNull(Automatic.SUMMARY.takeIf { summary != null }, Automatic.METHODS.takeIf { code != null })
            if (shown.isEmpty()) return@askTool
            val consent = settings.automaticConsentOf(project, shown)
            if (ask) {
                val preview = Preview(
                    connection, listOfNotNull(summary?.prompt) + code?.batches.orEmpty().map { it.prompt },
                    summary?.skipped.orEmpty() + code?.skipped.orEmpty(), (summary?.masked ?: 0) + (code?.masked ?: 0),
                )
                val yes = withContext(Dispatchers.EDT) { confirmAutomatic(preview, shown).also { if (it) unasked = unasked - shown } }
                if (!yes) return@askTool
                consent.give(connection)
            }
            if (summary != null) {
                val made = summarise(target, key, changed, summary, connection, summariser(connection, consent))
                if (made != null) withContext(Dispatchers.EDT) { notify("The summary is ready", made.overview) }
            }
            if (code != null) {
                val sent = methods.without(code.skipped.map { it.id }.toSet())
                explain(target, methods, code, connection, explainer(connection, "Explaining with ${connection.provider.name}", "Explaining $sent…", always = false, consent), over)
            }
        }
    }

    private fun toolFinished(stopped: Boolean) {
        val automatic = automaticFor
        automaticFor = null
        val next = startsLater && !stopped
        startsLater = false
        if (stopped && automatic != null) stoppedFor += automatic
        if (next) startAutomatically()
    }

    private fun showPopup(view: SummaryView) {
        summaryPopup?.cancel()
        lateinit var popup: JBPopup
        val content = summaryPanel(view, { it in toReview && it !in options.absent }, again = {
            popup.cancel()
            summarise()
        }) { id ->
            if (id in options.absent || id !in toReview) return@summaryPanel
            reveal(id)
            open(id, focus = false)
        }
        popup = createResultPopup("Summary of the Change", content)
        summaryPopup = popup
        Disposer.register(this, popup)
        toolWindow()?.component?.let(popup::showInCenterOf)
    }

    private fun leaveOut(wanted: Unexplained, members: Map<String, MapMember>, skipped: List<Skipped>) {
        if (skipped.isEmpty()) return
        val ids = skipped.map { it.id }.toSet()
        val all = wanted.methods.map { it.explainable() } + wanted.connections.mapNotNull { it.explainable(members) } + listOfNotNull(wanted.flow?.explainable())
        leftOut += all.filter { it.id in ids }
        redraw()
    }

    private fun Source.toMethod(id: String, explain: Boolean, connections: List<ConnectionSource>) =
        MethodSource(id, path, hash, code, calls.map { Called(it.label, it.path) }, explain, connections, language)

    private fun source(flow: MapFlow, model: MapModel, steps: Map<String, Source?>) = FlowSource(
        flow.id, flow.label, flow.contentHash,
        flow.steps.mapNotNull { id ->
            val path = steps[id]?.path ?: return@mapNotNull null
            val condition = flow.conditions[id]?.let { " (inside $it)" }.orEmpty()
            Called(nameOf(id, model) + condition, path)
        },
    )

    /** Says only what the developer would not see for themselves on the map. */
    private fun say(outcome: Outcome, explained: Unexplained, over: Int) {
        val parts = listOfNotNull(
            if (explained.isEmpty) null else "Explained $explained. Rest the pointer on one to read it.",
            over.takeIf { it > 0 }?.let { "${count(it, "more changed method")} in view left for you to explain with the bulb." },
            skippedText(outcome.skipped),
            outcome.missing.takeIf { it > 0 }?.let { "$it got no answer." },
            outcome.rejected.takeIf { it > 0 }?.let { "${count(it, "answer")} about something else ignored." },
        )
        notify(if (explained.isEmpty) "Nothing was explained" else "Explanations are ready", parts.joinToString(" "))
    }

    /** The window says it. When that is closed, a notification does. */
    private fun fail(title: String, text: String) {
        note(ExplainNote(text))
        if (!isWindowOpen(project)) notify(title, text)
    }

    fun stopExplaining() {
        explaining?.cancel()
    }

    fun dismissNote() = note(null)

    fun turnExplanationsOff() {
        stopExplaining()
        settings.turnOff(project)
        redraw()
    }

    fun forgetExplanations() {
        scope.launch {
            withContext(Dispatchers.EDT) { (history + listOfNotNull(open)).forEach { it.unsaved.clear() } }
            withContext(Dispatchers.IO) {
                explanations.clear()
                summaries.clear()
            }
            withContext(Dispatchers.EDT) { redraw() }
        }
    }

    fun openSettings() = ShowSettingsUtil.getInstance().showSettingsDialog(project, ExplainConfigurable::class.java)

    private fun note(note: ExplainNote?) {
        explainNote = note
        listener?.stateChanged()
    }

    // Before and after

    private fun differenceFile(id: String) = open?.let { open ->
        val path = grouped?.fileOfAnchor()?.get(id)?.path ?: id
        open.changes.files.firstOrNull { it.newPath == path }
    }

    /** Replaced in tests. */
    internal var showDiff: (SimpleDiffRequest) -> Unit = { DiffManager.getInstance().showDiff(project, it) }
    private val inDiff = InDiff(project, this)

    /** Goes to [line] of the code on disk, or else to where [id] is. With [replace], the last diff opened that way makes room. */
    fun showDifference(id: String, line: Int? = null, replace: Boolean = false) {
        val open = open ?: return
        val change = differenceFile(id) ?: return
        val changeScope = (open.start as? Start.Changes)?.scope
        scope.launch {
            val at = open.map.locate(id)
            withContext(Dispatchers.EDT) {
                val contents = DiffContentFactory.getInstance()
                val type = FileTypeManager.getInstance().getFileTypeByFileName(change.newPath)
                fun content(version: Version?): DiffContent = when (version) {
                    null -> contents.createEmpty()
                    is Version.Text -> contents.create(project, version.text, type)
                    Version.Working -> open.changes.root.findFileByRelativePath(change.newPath)?.let { contents.create(project, it) } ?: contents.createEmpty()
                }
                val before = if (changeScope is Scope.Branch) "Where the branch split from ${open.changes.base}" else "Last commit"
                val after = if (changeScope is Scope.Staged) "Staged" else "Now"
                val request = SimpleDiffRequest(change.newPath.substringAfterLast('/'), content(change.old), content(change.new), before, after)
                val onDisk = at?.let { FileDocumentManager.getInstance().getDocument(it.file) }
                val now = onDisk?.let {
                    val there = line ?: it.getLineNumber(at.offset)
                    (change.new as? Version.Text)?.let { version -> lineIn(version.text, it.text, there) } ?: there
                }
                val (side, target) = if (now != null) Side.RIGHT to now else Side.LEFT to oldLine(change.old, id)
                if (target != null) request.putUserData(DiffUserDataKeys.SCROLL_TO_LINE, Pair.create(side, target))
                shrink()
                lineMark.clear()
                inDiff.open(request, side, target, replace) { showDiff(request) }
            }
        }
    }

    /** Deleted code only exists in the old text, where a search for its name is close enough to scroll to. */
    private fun oldLine(old: Version.Text?, id: String): Int? {
        val name = member(id)?.signature?.substringBefore('(')?.substringBefore(':') ?: return null
        val offset = old?.text?.let { Regex("\\b${Regex.escape(name)}\\b").find(it)?.range?.first } ?: return null
        return old.text.take(offset).count { it == '\n' }
    }

    // The window

    val expanded: Boolean get() = toolWindow()?.let { ToolWindowManager.getInstance(project).isMaximized(it) } == true

    fun toggleExpanded() {
        val window = toolWindow() ?: return
        ToolWindowManager.getInstance(project).setMaximized(window, !expanded)
        // Otherwise the button in the title bar keeps its old picture until the next click or key press.
        ActivityTracker.getInstance().inc()
    }

    /** Gives the editor its room back, so the code that was opened can be seen. */
    private fun shrink() {
        if (expanded) toggleExpanded()
    }

    /** The code moved since the map was drawn. The bar offers a refresh. */
    private fun notThere() {
        open?.broken = true
        listener?.stateChanged()
    }

    /** Counted at once, whatever is on screen, so that Back knows about it. */
    private fun codeChanged(file: VirtualFile) {
        if (!builder.handles(file.path)) return
        val known = stale
        edited[file] = edits.incrementAndGet()
        if (!known) onEdt { listener?.stateChanged() }
    }

    private fun remember(map: Open) {
        history.addLast(map)
        if (history.size > MAX_HISTORY) history.removeFirst()
    }

    /** Replaces the map with a message. Back still leads to the map that was open. */
    private fun say(text: String) {
        open?.let(::remember)
        open = null
        projection = null
        unexplained = Unexplained(emptyList(), emptyList(), null)
        toReview = emptyMap()
        progress = ReviewProgress(0, 0, 0)
        grouped = null
        message = text
        listener?.messageShown(text)
        listener?.stateChanged()
    }

    private class Choice(private val text: String, val run: () -> Unit) {
        override fun toString() = text
    }

    private fun choose(title: String, choices: List<Choice>) =
        JBPopupFactory.getInstance().createPopupChooserBuilder(choices)
            .setTitle(title).setNamerForFiltering { it.toString() }.setItemChosenCallback { it.run() }.createPopup()

    /**
     * Cancels what was running, except that two steps added quickly after each other both count. With [needsAhead], it waits
     * for what is being looked up ahead, because it is about to need the same.
     */
    private fun launchWork(growing: Boolean = false, needsAhead: Boolean = false, action: suspend () -> Unit) {
        val previous = work
        if (!growing || !this.growing) previous?.cancel()
        this.growing = growing
        val next = scope.launch {
            previous?.join()
            ahead?.let {
                if (!needsAhead) it.cancel()
                it.join()
            }
            try {
                action()
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                LOG.error("The map could not be read", e)
                withContext(Dispatchers.EDT) { say("The code could not be read. ${e.message.orEmpty()}") }
            }
        }
        work = next
        listener?.stateChanged()
        next.invokeOnCompletion { onEdt { listener?.stateChanged() } }
    }

    private fun onEdt(action: () -> Unit) {
        scope.launch(Dispatchers.EDT) { action() }
    }

    override fun dispose() {
        listener = null
        // The IDE can hold on to a closed window for a while. The maps need not wait for that.
        history.clear()
        edited.clear()
        open = null
        grouped = null
        projection = null
        toReview = emptyMap()
    }

    companion object {
        fun of(project: Project): DiffMapService = project.service()

        /** Another tool may be chosen now, or none, which decides whether explanations are shown. */
        internal fun settingsChanged() = ProjectManager.getInstance().openProjects.mapNotNull { it.serviceIfCreated<DiffMapService>() }.forEach {
            it.leftOut.clear()
            it.redraw()
        }
    }
}

internal fun Toggles.with(kind: MemberKind) = when (kind) {
    MemberKind.CONSTRUCTOR -> copy(constructors = true)
    MemberKind.FIELD -> copy(fields = true)
    MemberKind.PROPERTY -> copy(accessors = true)
    MemberKind.METHOD -> this
}
