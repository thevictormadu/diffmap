package dev.diffmap.ui

import com.intellij.openapi.project.Project
import com.intellij.openapi.ui.DialogWrapper
import com.intellij.openapi.ui.popup.JBPopup
import com.intellij.openapi.ui.popup.JBPopupFactory
import com.intellij.ui.components.ActionLink
import com.intellij.ui.components.JBLabel
import com.intellij.ui.components.JBScrollPane
import com.intellij.ui.components.JBTextArea
import com.intellij.util.ui.JBUI
import com.intellij.util.ui.UIUtil
import dev.diffmap.analysis.anyOf
import dev.diffmap.analysis.languageNames
import dev.diffmap.explain.Compared
import dev.diffmap.explain.Skipped
import dev.diffmap.view.count
import java.awt.BorderLayout
import java.awt.Dimension
import java.awt.Rectangle
import javax.swing.BoxLayout
import javax.swing.JComponent
import javax.swing.JPanel
import javax.swing.Scrollable

/** Takes the text of the task. Nothing is sent from here: the preview comes next. */
internal class TaskDialog(project: Project, before: String, tool: String) : DialogWrapper(project) {
    private val area = JBTextArea(before).apply {
        lineWrap = true
        wrapStyleWord = true
        emptyText.text = "The task, ticket or prompt"
        accessibleContext.accessibleName = "The task, ticket or prompt"
    }
    private val hint = "Paste what was asked for. $tool compares it with the whole change on this map. You see exactly what is sent first."
    val task: String get() = area.text.trim()

    init {
        title = "Compare with the Task"
        setOKButtonText("Next")
        init()
    }

    override fun createCenterPanel(): JComponent = JPanel(BorderLayout(0, JBUI.scale(8))).apply {
        add(JBLabel("<html>$hint</html>").apply { setAllowAutoWrapping(true) }, BorderLayout.NORTH)
        add(JBScrollPane(area), BorderLayout.CENTER)
        preferredSize = JBUI.size(560, 320)
    }

    override fun getPreferredFocusedComponent() = area
    override fun doValidate() = null
    override fun doOKAction() {
        if (task.isNotEmpty()) super.doOKAction()
    }
}

/** What a comparison found, with what it could not see. [others] counts changed files that the map cannot show. */
internal class TaskResult(val compared: Compared, val names: Map<String, String>, val others: Int, val change: Set<Any>)

internal fun summaryOf(compared: Compared) =
    "${compared.askedNotFound.size} asked for, not found. ${compared.foundNotAsked.size} found, not asked for."

/** What the tool did not see. That matters most for what it says is missing. */
internal fun notSeen(skipped: List<Skipped>, others: Int, rejected: Int): String? = listOfNotNull(
    skippedText(skipped)?.let { "Files not sent: $it" },
    others.takeIf { it > 0 }?.let { "${count(it, "changed file")} not ${anyOf(languageNames())}, so not sent." },
    rejected.takeIf { it > 0 }?.let { "${count(it, "answer")} about code that is not in the change ignored." },
).joinToString(" ").ifEmpty { null }

/** Stays open beside the code until it is closed, so the questions can be gone through one by one. */
internal fun createTaskPopup(result: TaskResult, outOfDate: Boolean, open: (String) -> Unit): JBPopup {
    return createResultPopup("Compared with the Task", resultPanel(result, outOfDate, open))
}

internal fun createResultPopup(title: String, content: JComponent): JBPopup {
    val scroll = JBScrollPane(content).apply {
        border = JBUI.Borders.empty()
        preferredSize = JBUI.size(420, 380)
    }
    return JBPopupFactory.getInstance().createComponentPopupBuilder(scroll, content)
        .setTitle(title).setMovable(true).setResizable(true).setRequestFocus(false).setFocusable(true)
        .setCancelOnClickOutside(false).setCancelOnWindowDeactivation(false).setCancelOnOtherWindowOpen(false)
        .setCancelButton(com.intellij.openapi.ui.popup.IconButton("Close", com.intellij.icons.AllIcons.Actions.Close, com.intellij.icons.AllIcons.Actions.CloseHovered))
        .createPopup()
}

internal fun resultPanel(result: TaskResult, outOfDate: Boolean, open: (String) -> Unit): JComponent = FollowsWidth().apply {
    val compared = result.compared
    fun row(part: JComponent, top: Int) = add(part.apply {
        alignmentX = 0f
        border = JBUI.Borders.emptyTop(top)
    })
    fun text(text: String, top: Int, faint: Boolean = false) = row(WrappingText().apply {
        this.text = text
        if (faint) foreground = UIUtil.getContextHelpForeground()
    }, top)
    fun heading(text: String) = row(JBLabel(text).apply { font = JBUI.Fonts.label().asBold() }, 14)

    text("AI comparison · ${compared.provider}. Questions to check, not findings.", 0, faint = true)
    if (outOfDate) text("The change is different now. Compare again for an answer about the code as it is.", 6)
    heading("Asked for, not found")
    if (compared.askedNotFound.isEmpty()) text("Nothing to check.", 4, faint = true)
    for (missing in compared.askedNotFound) {
        text(missing.question, 6)
        text(missing.quote?.let { "Task: “$it”" } ?: "The tool gave no words from the task for this.", 1, faint = true)
    }
    heading("Found, not asked for")
    if (compared.foundNotAsked.isEmpty()) text("Nothing to check.", 4, faint = true)
    for (extra in compared.foundNotAsked) {
        text(extra.question, 6)
        val name = result.names[extra.id] ?: extra.id
        row(ActionLink(name) { open(extra.id) }.apply { toolTipText = name }, 1)
    }
    notSeen(compared.skipped, result.others, compared.rejected)?.let { text(it, 14, faint = true) }
}

/** As wide as the window, so the text wraps and only scrolls down. */
internal class FollowsWidth : JPanel(), Scrollable {
    init {
        layout = BoxLayout(this, BoxLayout.Y_AXIS)
        border = JBUI.Borders.empty(10, 14, 14, 14)
    }

    override fun getPreferredScrollableViewportSize(): Dimension = preferredSize
    override fun getScrollableUnitIncrement(visible: Rectangle, orientation: Int, direction: Int) = JBUI.scale(16)
    override fun getScrollableBlockIncrement(visible: Rectangle, orientation: Int, direction: Int) = visible.height
    override fun getScrollableTracksViewportWidth() = true
    override fun getScrollableTracksViewportHeight() = false
}
