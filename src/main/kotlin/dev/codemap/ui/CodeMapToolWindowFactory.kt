package dev.codemap.ui

import com.intellij.openapi.project.DumbAware
import com.intellij.openapi.project.Project
import com.intellij.openapi.util.Disposer
import com.intellij.openapi.wm.ToolWindow
import com.intellij.openapi.wm.ToolWindowFactory

class CodeMapToolWindowFactory : ToolWindowFactory, DumbAware {
    override fun createToolWindowContent(project: Project, toolWindow: ToolWindow) {
        val parent = Disposer.newDisposable("Code Map")
        val panel = CodeMapPanel(CodeMapService.of(project), parent)
        val content = toolWindow.contentManager.factory.createContent(panel, null, false)
        content.setDisposer(parent)
        toolWindow.contentManager.addContent(content)
        toolWindow.setTitleActions(listOf(ExpandAction(CodeMapService.of(project))))
        toolWindow.setAdditionalGearActions(createWindowMenu(CodeMapService.of(project)))
        openAtHalfWidth(project, toolWindow)
    }
}
