package dev.diffmap.ui

import com.intellij.openapi.project.DumbAware
import com.intellij.openapi.project.Project
import com.intellij.openapi.util.Disposer
import com.intellij.openapi.wm.ToolWindow
import com.intellij.openapi.wm.ToolWindowFactory

class DiffMapToolWindowFactory : ToolWindowFactory, DumbAware {
    override fun createToolWindowContent(project: Project, toolWindow: ToolWindow) {
        val parent = Disposer.newDisposable("DiffMap")
        val panel = DiffMapPanel(DiffMapService.of(project), parent)
        val content = toolWindow.contentManager.factory.createContent(panel, null, false)
        content.setDisposer(parent)
        toolWindow.contentManager.addContent(content)
        toolWindow.setTitleActions(listOf(ExpandAction(DiffMapService.of(project))))
        toolWindow.setAdditionalGearActions(createWindowMenu(DiffMapService.of(project)))
        openAtHalfWidth(project, toolWindow)
    }
}
