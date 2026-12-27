package dev.codemap.ui

import com.intellij.openapi.util.text.StringUtil
import com.intellij.ui.CollectionListModel
import com.intellij.ui.ColoredListCellRenderer
import com.intellij.ui.SimpleTextAttributes
import com.intellij.ui.components.ActionLink
import com.intellij.ui.components.JBLabel
import com.intellij.ui.components.JBList
import com.intellij.ui.components.JBScrollPane
import com.intellij.util.ui.JBUI
import com.intellij.util.ui.UIUtil
import dev.codemap.analysis.MAX_FLOW_MEMBERS
import dev.codemap.explain.Found
import dev.codemap.model.MapFlow
import dev.codemap.view.count
import dev.codemap.view.sentence
import dev.codemap.view.title
import java.awt.BorderLayout
import java.awt.FlowLayout
import javax.swing.JList
import javax.swing.JPanel
import javax.swing.ListSelectionModel
import javax.swing.ScrollPaneConstants

private const val VISIBLE_FLOWS = 3

/** Lists the flows above the map. Choosing one numbers its steps and dims the rest. */
internal class FlowStrip(private val service: CodeMapService) : JPanel(BorderLayout()) {
    private val flows = CollectionListModel<MapFlow>()
    internal val list = JBList(flows)
    private val title = JBLabel()
    private val whole = ActionLink("Show whole map") { service.chooseFlow(null) }
    private val explain = ActionLink("Explain this flow") { service.options.flow?.let(service::explainFlow) }
    private val find = ActionLink("Find entry points") { service.findEntryPoints() }
    private val explained = JBLabel().apply {
        border = JBUI.Borders.empty(2, 8, 4, 8)
        setAllowAutoWrapping(true)
    }
    private var updating = false

    init {
        border = JBUI.Borders.customLineBottom(JBUI.CurrentTheme.ToolWindow.borderColor())
        title.foreground = UIUtil.getContextHelpForeground()
        title.toolTipText = "The likely path from reading the code, not a recorded run"
        add(JPanel(FlowLayout(FlowLayout.LEFT, JBUI.scale(8), JBUI.scale(3))).apply {
            add(title)
            add(whole)
            add(explain)
            add(find)
        }, BorderLayout.NORTH)
        list.selectionMode = ListSelectionModel.SINGLE_SELECTION
        list.cellRenderer = Renderer(service::explanationOf)
        list.accessibleContext.accessibleName = "Flows from code"
        list.addListSelectionListener { event ->
            if (!updating && !event.valueIsAdjusting) list.selectedValue?.let { service.chooseFlow(it.id) }
        }
        add(JBScrollPane(list, ScrollPaneConstants.VERTICAL_SCROLLBAR_AS_NEEDED, ScrollPaneConstants.HORIZONTAL_SCROLLBAR_NEVER).apply {
            border = JBUI.Borders.empty()
        }, BorderLayout.CENTER)
        add(explained, BorderLayout.SOUTH)
        update()
    }

    fun update() {
        val model = service.model
        isVisible = model != null && (!model.flowsSearched || model.flows.isNotEmpty())
        if (model == null) return
        updating = true
        try {
            if (flows.items != model.flows) flows.replaceAll(model.flows)
            val chosen = model.flows.indexOfFirst { it.id == service.options.flow }
            if (chosen < 0) list.clearSelection() else if (list.selectedIndex != chosen) list.selectedIndex = chosen
            whole.isVisible = chosen >= 0
            explain.isVisible = chosen >= 0 && !service.explainingNow
            explained.text = model.flows.getOrNull(chosen)?.let(service::explanationOf)?.let { found ->
                "${found.title()}: ${found.explanation.summary}" + found.explanation.warning?.let { " Warning: $it" }.orEmpty()
            }.orEmpty()
            explained.isVisible = explained.text.isNotEmpty()
        } finally {
            updating = false
        }
        list.visibleRowCount = model.flows.size.coerceIn(1, VISIBLE_FLOWS)
        find.isVisible = !model.flowsSearched && !service.busy
        title.text = when {
            model.flowsSearched -> "Flow from code" + (if (model.flows.size > VISIBLE_FLOWS) " (${model.flows.size})" else "") +
                if (model.flowsComplete) "" else ". There may be more: the search stops after $MAX_FLOW_MEMBERS methods."
            service.busy -> "Looking for flows…"
            else -> "Flow from code"
        }
        list.parent.parent.isVisible = model.flows.isNotEmpty()
        revalidate()
        repaint()
    }

    private class Renderer(private val explanationOf: (MapFlow) -> Found?) : ColoredListCellRenderer<MapFlow>() {
        override fun customizeCellRenderer(list: JList<out MapFlow>, flow: MapFlow, index: Int, selected: Boolean, hasFocus: Boolean) {
            // A method and what implements it have the same name, which only needs saying once.
            val names = flow.steps.map { it.substringAfter('#').substringBefore('(') }
            val steps = names.filterIndexed { i, name -> i == 0 || names[i - 1] != name }.joinToString(", ")
            append(flow.label, SimpleTextAttributes.REGULAR_BOLD_ATTRIBUTES)
            if (flow.lookHard > 0) append("  ${flow.lookHard} to look hard at", SimpleTextAttributes(SimpleTextAttributes.STYLE_PLAIN, MapTheme.flagColor))
            val left = if (flow.notFollowed > 0) "${count(flow.notFollowed, "call")} not followed" else null
            // Before the steps, because a long row is cut off at its end.
            if (left != null) append("  $left", SimpleTextAttributes.GRAYED_ATTRIBUTES)
            append("  $steps", SimpleTextAttributes.GRAYED_ATTRIBUTES)
            val lines = listOfNotNull(listOfNotNull("${flow.label}: $steps", left).joinToString(". "), explanationOf(flow)?.sentence())
            toolTipText = lines.flatMap { it.lines() }.joinToString("<br>", "<html>") { StringUtil.escapeXmlEntities(it) }
        }
    }
}
