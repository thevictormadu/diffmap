package dev.diffmap.ui

import com.intellij.ui.JBColor
import com.intellij.ui.components.ActionLink
import com.intellij.util.ui.JBUI
import com.intellij.util.ui.UIUtil
import java.awt.BorderLayout
import java.awt.FlowLayout
import javax.swing.JPanel

/** Says why the AI tool could not answer. Hidden otherwise. */
internal class ExplainBar(private val service: DiffMapService) : JPanel(BorderLayout()) {
    private val text = WrappingText()
    private val settings = ActionLink("Settings") { service.openSettings() }
    private val dismiss = ActionLink("Dismiss") { service.dismissNote() }

    init {
        text.foreground = UIUtil.getErrorForeground()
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
        revalidate()
        repaint()
    }
}

/** Says what the AI tool is doing, and can stop it. */
internal class WorkBar(private val service: DiffMapService) : JPanel(BorderLayout()) {
    private val text = WrappingText().apply { border = JBUI.Borders.empty(4, 8) }
    private val stop = ActionLink("Stop") { service.stopExplaining() }

    init {
        border = JBUI.Borders.customLineTop(JBColor.border())
        add(text, BorderLayout.CENTER)
        add(JPanel(BorderLayout()).apply {
            isOpaque = false
            border = JBUI.Borders.empty(4, 0, 0, 8)
            add(stop, BorderLayout.NORTH)
        }, BorderLayout.EAST)
        update()
    }

    fun update() {
        isVisible = service.working != null
        text.text = service.working.orEmpty()
        revalidate()
        repaint()
    }
}
