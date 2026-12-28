package dev.diffmap

import com.intellij.openapi.project.Project
import com.intellij.testFramework.PlatformTestUtil
import com.intellij.testFramework.fixtures.BasePlatformTestCase
import dev.diffmap.loading.BuildTool
import dev.diffmap.loading.LoadState
import dev.diffmap.loading.ProjectLoading
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.runBlocking

class ProjectLoadingTest : BasePlatformTestCase() {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private var neverLoaded: Boolean? = null
    private var settingUp = false
    private lateinit var loading: ProjectLoading

    override fun setUp() {
        super.setUp()
        val tool = object : BuildTool {
            override val buildFiles = setOf("no such file")
            override fun isNeverLoaded(project: Project) = neverLoaded
        }
        loading = ProjectLoading(project, scope).also {
            it.tools = { listOf(tool) }
            it.settingUp = { settingUp }
        }
    }

    override fun tearDown() {
        scope.cancel()
        super.tearDown()
    }

    private fun now() = runBlocking { loading.now().state }

    /** The IDE announces each change of what is replaced here. */
    private fun lookAgain() = loading.ended("nothing", true)
    private fun wait(state: LoadState) =
        PlatformTestUtil.waitWithEventsDispatching({ "$state expected, not ${loading.loaded.value}" }, { loading.loaded.value.state == state }, 10)

    fun `test a project without a build tool is never waited for`() {
        settingUp = true // Reading the history of Git, for example.
        assertEquals(LoadState.DONE, now())
    }

    fun `test the time before a build tool starts counts as loading`() {
        neverLoaded = true
        settingUp = true
        assertEquals(LoadState.RUNNING, now())
        lookAgain()
        wait(LoadState.RUNNING)
        settingUp = false
        lookAgain()
        wait(LoadState.NOT_LOADED) // It never started, for example because the project is not trusted.
        neverLoaded = false
        settingUp = true // It can stay on long after.
        lookAgain()
        wait(LoadState.DONE)
    }

    fun `test loading ends once, after its last part`() {
        loading.started("files")
        wait(LoadState.RUNNING)
        loading.ended("files", true)
        loading.started("folders") // Follows at once.
        Thread.sleep(1_000)
        assertEquals(LoadState.RUNNING, loading.loaded.value.state)
        assertEquals(0, loading.loaded.value.times)
        loading.ended("folders", true)
        wait(LoadState.DONE)
        assertEquals(1, loading.loaded.value.times)
    }

    fun `test a failed part is remembered until it works`() {
        loading.started("files")
        wait(LoadState.RUNNING)
        loading.ended("files", false)
        loading.started("folders")
        loading.ended("folders", true)
        wait(LoadState.FAILED)
        loading.started("files")
        wait(LoadState.RUNNING)
        loading.ended("files", true)
        wait(LoadState.DONE)
    }
}
