package dev.codemap.ui

import com.intellij.ui.components.ActionLink
import com.intellij.util.ui.JBUI
import com.intellij.util.ui.UIUtil
import java.awt.BorderLayout
import java.awt.FlowLayout
import javax.swing.JPanel

/** Says why the AI tool could not answer, or what was left out. Hidden otherwise. */
internal class ExplainBar(private val service: CodeMapService) : JPanel(BorderLayout()) {
    private val text = WrappingText()
    private val settings = ActionLink("Settings") { service.openSettings() }
    private val dismiss = ActionLink("Dismiss") { service.dismissNote() }

    init {
        border = JBUI.Borders.merge(JBUI.Borders.empty(3, 8), JBUI.Borders.customLineBottom(JBUI.CurrentTheme.ToolWindow.borderColor()), true)
        add(text, BorderLayout.CENTER)
        add(JPanel(FlowLayout(FlowLayout.RIGHT, JBUI.scale(8), 0)).apply {
            isOpaque = false
            add(settings)
            add(dismiss)
        }, BorderLayout.EAST)
        update()
    }

    fun update() {
        val note = service.explainNote
        isVisible = note != null
        if (note == null) return
        text.text = note.text
        text.foreground = if (note.failed) UIUtil.getErrorForeground() else UIUtil.getLabelForeground()
        settings.isVisible = note.failed
        revalidate()
        repaint()
    }
}
