package dev.diffmap.ui

import com.intellij.ui.components.ActionLink
import com.intellij.ui.components.JBLabel
import com.intellij.util.ui.JBUI
import com.intellij.util.ui.UIUtil
import dev.diffmap.explain.Summary
import javax.swing.JComponent

/** A kept summary, and whether the change is different by now. */
internal class SummaryView(val summary: Summary, val outOfDate: Boolean)

/** How many links an item shows before the rest is asked for. */
private const val MAX_LINKS = 3

/** What the change did, with links to the code of each item. What is not [onMap] any more is only named. */
internal fun summaryPanel(view: SummaryView, onMap: (String) -> Boolean, again: () -> Unit, open: (String) -> Unit): JComponent = FollowsWidth().apply {
    val summary = view.summary
    fun row(part: JComponent, top: Int) = add(part.apply {
        alignmentX = 0f
        border = JBUI.Borders.emptyTop(top)
    })
    fun text(text: String, top: Int, faint: Boolean = false) = row(WrappingText().apply {
        this.text = text
        if (faint) foreground = UIUtil.getContextHelpForeground()
    }, top)

    text("AI summary · ${summary.provider}. It can be wrong, so check it against the code.", 0, faint = true)
    if (view.outOfDate) text("Out of date. The change is different now.", 6)
    text(summary.overview, 10)
    if (summary.items.isNotEmpty()) row(JBLabel("What was done").apply { font = JBUI.Fonts.label().asBold() }, 14)
    for (item in summary.items) {
        text(item.text, 8)
        val links = item.ids.map { id ->
            val name = summary.names[id] ?: id
            val link = if (onMap(id)) ActionLink(name) { open(id) } else JBLabel(name).apply { foreground = UIUtil.getContextHelpForeground() }
            // A long name is cut off at the edge of the window.
            link.apply { toolTipText = name }
        }
        links.forEach { row(it, 1) }
        val rest = links.drop(MAX_LINKS)
        if (rest.isEmpty()) continue
        rest.forEach { it.isVisible = false }
        lateinit var more: ActionLink
        more = ActionLink("Show ${rest.size} more") {
            rest.forEach { it.isVisible = true }
            more.isVisible = false
            revalidate()
        }
        row(more, 1)
    }
    summary.notSeen?.let { text(it, 14, faint = true) }
    row(ActionLink("Summarise again") { again() }, 14)
}
