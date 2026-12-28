package dev.diffmap.ui

import com.intellij.util.ui.JBUI
import com.intellij.util.ui.UIUtil
import java.awt.event.ComponentAdapter
import java.awt.event.ComponentEvent
import javax.swing.JTextArea

/** Text that looks like a label, but wraps to the width it is given and can be selected. Never read as HTML. */
internal open class WrappingText : JTextArea() {
    init {
        isEditable = false
        isOpaque = false
        lineWrap = true
        wrapStyleWord = true
        border = JBUI.Borders.empty()
        font = UIUtil.getLabelFont()
        addComponentListener(object : ComponentAdapter() {
            private var width = 0

            // The height depends on the width, which is only known now.
            override fun componentResized(event: ComponentEvent) {
                if (event.component.width == width) return
                width = event.component.width
                revalidate()
            }
        })
    }

    override fun updateUI() {
        super.updateUI()
        font = UIUtil.getLabelFont()
    }
}
