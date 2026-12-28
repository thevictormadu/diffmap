package dev.diffmap.ui

import com.intellij.openapi.util.text.StringUtil
import com.intellij.util.ui.JBUI
import com.intellij.util.ui.UIUtil
import java.awt.Cursor
import java.awt.event.MouseAdapter
import java.awt.event.MouseEvent

private const val SEPARATOR = " · "

/** How much of the map is shown and hidden, in one short line. Pointing at it says what is hidden, and a click keeps that open. */
internal class StatusLine : WrappingText() {
    private var short = ""
    private var all = ""
    private var open = false

    init {
        border = JBUI.Borders.empty(4, 8)
        foreground = UIUtil.getContextHelpForeground()
        cursor = Cursor.getPredefinedCursor(Cursor.HAND_CURSOR)
        addMouseListener(object : MouseAdapter() {
            override fun mouseClicked(event: MouseEvent) {
                if (selectedText != null) return
                open = !open
                update()
            }
        })
    }

    fun show(short: List<String>, all: List<String>) {
        this.short = short.joinToString(SEPARATOR)
        this.all = all.joinToString(SEPARATOR)
        update()
    }

    private fun update() {
        text = if (open) all else short
        val parts = all.split(SEPARATOR).joinToString("<br>") { StringUtil.escapeXmlEntities(it) }
        toolTipText = if (all.isEmpty()) null else if (open) "Click to show less" else "<html>$parts<br><br>Click to keep this open</html>"
        // The function, not the field of the same name, which is empty until the first call.
        getAccessibleContext().accessibleDescription = all
    }
}
