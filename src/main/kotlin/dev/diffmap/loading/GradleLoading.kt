package dev.diffmap.loading

import com.intellij.openapi.externalSystem.model.ProjectSystemId
import com.intellij.openapi.externalSystem.model.task.ExternalSystemTaskId
import com.intellij.openapi.externalSystem.model.task.ExternalSystemTaskNotificationListener
import com.intellij.openapi.externalSystem.model.task.ExternalSystemTaskType
import com.intellij.openapi.externalSystem.service.project.ProjectDataManager
import com.intellij.openapi.externalSystem.service.project.manage.ProjectDataImportListener
import com.intellij.openapi.externalSystem.util.ExternalSystemApiUtil
import com.intellij.openapi.project.Project

internal class Gradle : BuildTool {
    override val buildFiles = setOf("settings.gradle.kts", "settings.gradle", "build.gradle.kts", "build.gradle")

    override fun isNeverLoaded(project: Project): Boolean? {
        val id = ProjectSystemId.findById("GRADLE") ?: return null
        val linked = ExternalSystemApiUtil.getSettings(project, id).linkedProjectsSettings.mapNotNull { it.externalProjectPath }
        if (linked.isEmpty()) return null
        return linked.any { ProjectDataManager.getInstance().getExternalProjectData(project, id, it)?.externalProjectStructure == null }
    }
}

/** Gradle, and any other tool that the IDE runs the same way, reads the build files. */
internal class BuildFilesRead : ExternalSystemTaskNotificationListener {
    override fun onStart(projectPath: String, id: ExternalSystemTaskId) = tell(id) { started(projectPath) }
    override fun onSuccess(projectPath: String, id: ExternalSystemTaskId) = tell(id) { ended(projectPath, true) }
    override fun onFailure(projectPath: String, id: ExternalSystemTaskId, exception: Exception) = tell(id) { ended(projectPath, false) }
    override fun onCancel(projectPath: String, id: ExternalSystemTaskId) = tell(id) { ended(projectPath, false) }

    private fun tell(id: ExternalSystemTaskId, what: ProjectLoading.() -> Unit) {
        if (id.type == ExternalSystemTaskType.RESOLVE_PROJECT) id.findProject()?.takeIf { !it.isDisposed }?.let { ProjectLoading.of(it).what() }
    }
}

/** What was read becomes folders and libraries of the project. This also finishes after a failure to read them. */
internal class FoldersFilledIn(private val project: Project) : ProjectDataImportListener {
    override fun onImportStarted(projectPath: String?) = ProjectLoading.of(project).started(name(projectPath))
    override fun onImportFinished(projectPath: String?) = ProjectLoading.of(project).ended(name(projectPath), true)
    override fun onImportFailed(projectPath: String?, t: Throwable) = ProjectLoading.of(project).ended(name(projectPath), false)

    private fun name(projectPath: String?) = "folders of $projectPath"
}
