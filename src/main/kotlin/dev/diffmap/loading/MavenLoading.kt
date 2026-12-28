package dev.diffmap.loading

import com.intellij.openapi.project.Project
import org.jetbrains.idea.maven.project.MavenProjectsManager
import org.jetbrains.idea.maven.project.MavenSyncListener

internal class Maven : BuildTool {
    override val buildFiles = setOf("pom.xml")

    override fun isNeverLoaded(project: Project): Boolean? =
        MavenProjectsManager.getInstanceIfCreated(project)?.takeIf { it.isMavenizedProject }?.let { !it.hasProjects() }
}

internal class MavenSync : MavenSyncListener {
    override fun syncStarted(project: Project) = ProjectLoading.of(project).started(NAME)

    /** A failure ends the same way, but leaves a project without modules, or one that could not be read. */
    override fun syncFinished(project: Project) {
        val found = MavenProjectsManager.getInstanceIfCreated(project)?.projects.orEmpty()
        ProjectLoading.of(project).ended(NAME, found.isNotEmpty() && found.none { it.hasReadingErrors() })
    }

    private companion object {
        const val NAME = "Maven"
    }
}
