package dev.codemap.ui

import com.intellij.ide.util.PropertiesComponent
import com.intellij.openapi.project.Project
import com.intellij.openapi.wm.ToolWindow
import com.intellij.openapi.wm.ToolWindowAnchor
import com.intellij.openapi.wm.ToolWindowType
import com.intellij.openapi.wm.WindowManager
import com.intellij.openapi.wm.ex.ToolWindowEx
import java.awt.event.ComponentAdapter
import java.awt.event.ComponentEvent
import javax.swing.SwingUtilities

private const val SIZED_KEY = "dev.codemap.toolWindowSized"

/**
 * Gives the map about half the IDE the first time it opens in a project.
 * After that the IDE remembers whatever position and size the developer chose.
 */
internal fun openAtHalfWidth(project: Project, toolWindow: ToolWindow) {
    val properties = PropertiesComponent.getInstance(project)
    if (toolWindow !is ToolWindowEx || properties.getBoolean(SIZED_KEY)) return

    val component = toolWindow.component
    fun widen() = SwingUtilities.invokeLater {
        if (project.isDisposed) return@invokeLater
        properties.setValue(SIZED_KEY, true)
        val frame = WindowManager.getInstance().getFrame(project) ?: return@invokeLater
        if (toolWindow.type == ToolWindowType.DOCKED && toolWindow.anchor == ToolWindowAnchor.RIGHT) {
            toolWindow.stretchWidth(frame.width / 2 - component.width)
        }
    }

    // The content can be created before or after the window gets its first size.
    if (component.width > 0) {
        widen()
        return
    }
    component.addComponentListener(object : ComponentAdapter() {
        override fun componentResized(event: ComponentEvent) {
            if (component.width == 0) return
            component.removeComponentListener(this)
            widen()
        }
    })
}
