package dev.codemap.ui

import com.intellij.openapi.diagnostic.logger
import com.intellij.openapi.project.DumbAware
import com.intellij.openapi.project.Project
import com.intellij.openapi.ui.ComboBox
import com.intellij.openapi.util.Disposer
import com.intellij.openapi.wm.ToolWindow
import com.intellij.openapi.wm.ToolWindowFactory
import com.intellij.ui.components.JBLabel
import com.intellij.util.ui.JBUI
import dev.codemap.model.Sample
import java.awt.BorderLayout
import java.awt.FlowLayout
import javax.swing.JPanel

private val LOG = logger<CodeMapToolWindowFactory>()

class CodeMapToolWindowFactory : ToolWindowFactory, DumbAware {
    override fun createToolWindowContent(project: Project, toolWindow: ToolWindow) {
        val content = toolWindow.contentManager.factory.createContent(null, null, false)
        val parent = Disposer.newDisposable("Code Map")
        content.setDisposer(parent)

        val status = JBLabel("Click a method").apply { border = JBUI.Borders.empty(4, 8) }
        val view = createMapView(parent, onSelect = { id ->
            LOG.info("Method selected: $id")
            status.text = "Selected: $id"
        })
        LOG.info("Code Map opened with ${view.javaClass.simpleName}")

        val samples = ComboBox(Sample.entries.toTypedArray()).apply {
            addActionListener { view.show((selectedItem as Sample).load()) }
        }
        content.component = JPanel(BorderLayout()).apply {
            add(JPanel(FlowLayout(FlowLayout.LEFT)).apply { add(JBLabel("Sample:")); add(samples) }, BorderLayout.NORTH)
            add(view.component, BorderLayout.CENTER)
            add(status, BorderLayout.SOUTH)
        }
        toolWindow.contentManager.addContent(content)
        openAtHalfWidth(project, toolWindow)
        view.show(Sample.ORDER_SERVICE.load())
    }
}
