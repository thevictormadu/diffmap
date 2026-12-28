package dev.diffmap.ui

import com.intellij.openapi.ui.popup.Balloon
import com.intellij.openapi.ui.popup.JBPopupFactory
import com.intellij.ui.awt.RelativePoint
import com.intellij.ui.components.ActionLink
import com.intellij.ui.components.JBLabel
import com.intellij.util.ui.JBUI
import java.awt.FlowLayout
import java.lang.ref.WeakReference
import javax.swing.JPanel

/** A link in a short message, and what it does. */
internal class HintLink(val text: String, val run: () -> Unit)

private var last = WeakReference<Balloon>(null)

/** A short message next to a method. It replaces the one before it. */
internal fun showHint(text: String, link: HintLink?, at: RelativePoint) {
    last.get()?.hide()
    lateinit var balloon: Balloon
    val content = JPanel(FlowLayout(FlowLayout.LEFT, JBUI.scale(8), 0)).apply {
        isOpaque = false
        add(JBLabel(text))
        if (link != null) add(ActionLink(link.text) {
            balloon.hide()
            link.run()
        })
    }
    content.accessibleContext.accessibleName = text
    balloon = JBPopupFactory.getInstance().createBalloonBuilder(content)
        .setFillColor(JBUI.CurrentTheme.Tooltip.background())
        .setBorderColor(JBUI.CurrentTheme.Tooltip.borderColor())
        .setAnimationCycle(0)
        .setRequestFocus(link != null)
        .createBalloon()
    last = WeakReference(balloon)
    balloon.show(at, Balloon.Position.below)
}
