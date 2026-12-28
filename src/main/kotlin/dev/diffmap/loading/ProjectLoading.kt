package dev.diffmap.loading

import com.intellij.openapi.application.readAction
import com.intellij.openapi.components.Service
import com.intellij.openapi.components.service
import com.intellij.openapi.extensions.ExtensionPointName
import com.intellij.openapi.project.Project
import com.intellij.openapi.project.guessProjectDir
import com.intellij.openapi.roots.ProjectRootManager
import com.intellij.platform.backend.observation.Observation
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import java.util.concurrent.ConcurrentHashMap

enum class LoadState {
    DONE, RUNNING,

    /** The last attempt failed or was cancelled. */
    FAILED,

    /** There is a build tool, but the IDE has not asked it about the project, for example because the project is not trusted. */
    NOT_LOADED,
}

/** [times] counts how often loading has ended, so that a map can tell whether that happened after it was drawn. */
data class Loaded(val state: LoadState, val times: Int)

/** Tells the IDE which code belongs to the project and what it uses, like Gradle or Maven. */
interface BuildTool {
    val buildFiles: Set<String>

    /** True once the tool belongs to the project but the project was never loaded with it, and false when it was. Null when it does not belong to it. */
    fun isNeverLoaded(project: Project): Boolean?

    companion object {
        val EP = ExtensionPointName<BuildTool>("dev.diffmap.buildTool")
    }
}

/** How long loading has to be over before it counts as over. It has several parts, with short gaps between them. */
private const val SETTLED = 700L

/**
 * Whether the IDE still finds out, from a build tool, which code belongs to the project. Until then there are no source
 * folders and libraries, so most calls lead nowhere. This is not about indexing, which reading the code waits for anyway.
 *
 * The IDE's own sign for a project being set up is only used before a tool starts. It also stands for work that does not
 * matter here, such as reading the history of Git, and can stay on long after loading has ended.
 */
@Service(Service.Level.PROJECT)
class ProjectLoading(private val project: Project, private val scope: CoroutineScope) {
    private val running: MutableSet<String> = ConcurrentHashMap.newKeySet()
    private val failed: MutableSet<String> = ConcurrentHashMap.newKeySet()
    private val changes = Channel<Unit>(Channel.CONFLATED)
    private val state = MutableStateFlow(Loaded(LoadState.DONE, 0))
    val loaded: StateFlow<Loaded> = state.asStateFlow()

    /** Replaced in tests. */
    internal var tools: () -> List<BuildTool> = { BuildTool.EP.extensionList }
    internal var settingUp: () -> Boolean = { Observation.configurationFlow(project).value }

    init {
        scope.launch { Observation.configurationFlow(project).collect { changes.trySend(Unit) } }
        scope.launch {
            for (change in changes) {
                if (find() == LoadState.RUNNING) publish(LoadState.RUNNING)
                else {
                    delay(SETTLED)
                    publish(find())
                }
            }
        }
    }

    /** [part] is what is loading. The same name ends it. */
    fun started(part: String) {
        running += part
        changes.trySend(Unit)
    }

    fun ended(part: String, success: Boolean) {
        if (success) failed -= part else failed += part
        running -= part
        changes.trySend(Unit)
    }

    /** Looks at once, without waiting for a pause. */
    suspend fun now() = find().let { found -> state.value.let { if (it.state == LoadState.RUNNING && found != it.state) it else Loaded(found, it.times) } }

    private fun publish(next: LoadState) = state.value.let { was ->
        state.value = Loaded(next, if (was.state == LoadState.RUNNING && next != LoadState.RUNNING) was.times + 1 else was.times)
    }

    private suspend fun find(): LoadState = when {
        running.isNotEmpty() -> LoadState.RUNNING
        failed.isNotEmpty() -> LoadState.FAILED
        !isMissing() -> LoadState.DONE
        settingUp() -> LoadState.RUNNING
        else -> LoadState.NOT_LOADED
    }

    private suspend fun isMissing(): Boolean {
        val tools = tools()
        val known = tools.map { it.isNeverLoaded(project) }
        if (true in known) return true
        if (false in known) return false
        // Just after a project is opened, no tool belongs to it yet, although its build file is there.
        val folder = project.guessProjectDir() ?: return false
        return tools.any { tool -> tool.buildFiles.any { folder.findChild(it) != null } } &&
            readAction { !project.isDisposed && ProjectRootManager.getInstance(project).contentSourceRoots.isEmpty() }
    }

    companion object {
        fun of(project: Project): ProjectLoading = project.service()
    }
}
