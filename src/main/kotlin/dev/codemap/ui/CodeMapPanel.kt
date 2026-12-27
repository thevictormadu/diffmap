package dev.codemap.ui

import com.intellij.openapi.Disposable
import com.intellij.openapi.actionSystem.ActionManager
import com.intellij.openapi.util.Disposer
import com.intellij.openapi.util.text.StringUtil
import com.intellij.ui.DocumentAdapter
import com.intellij.ui.EditorNotificationPanel
import com.intellij.ui.GotItTooltip
import com.intellij.ui.SearchTextField
import com.intellij.ui.components.JBLabel
import com.intellij.util.ui.JBUI
import com.intellij.util.ui.UIUtil
import dev.codemap.view.Projection
import java.awt.BorderLayout
import java.awt.CardLayout
import java.awt.event.KeyAdapter
import java.awt.event.KeyEvent
import javax.swing.JPanel
import javax.swing.SwingConstants
import javax.swing.event.DocumentEvent

/** The tool window: controls above, the map in the middle, and below it a count of everything that is not shown. */
class CodeMapPanel(private val service: CodeMapService, parent: Disposable) : JPanel(BorderLayout()), CodeMapListener {
    private val view = createMapView(parent, service)
    private val toolbar = ActionManager.getInstance().createActionToolbar("CodeMap", createToolbar(service, view::zoom), true)
    private val search = SearchTextField(false)
    private val cards = CardLayout()
    private val center = JPanel(cards)
    /** Fills the window, so that a long message wraps instead of being cut off. */
    private val message = JBLabel("", SwingConstants.CENTER).apply {
        foreground = UIUtil.getContextHelpForeground()
        border = JBUI.Borders.empty(24)
    }
    private val staleBar = EditorNotificationPanel(EditorNotificationPanel.Status.Warning).apply {
        text = "Code has changed."
        createActionLabel("Refresh") { service.refresh() }
        isVisible = false
    }
    private val explainBar = ExplainBar(service)
    // Long counts wrap in a narrow panel rather than being cut off.
    private val summary = WrappingText().apply {
        border = JBUI.Borders.empty(4, 8)
        foreground = UIUtil.getContextHelpForeground()
    }
    private var found = 0

    /** The IDE shows it once, and remembers when it has been read. */
    private val tip = GotItTooltip(
        "dev.codemap.first.map",
        "Click a method to open its code, or + to see who calls it and what it calls. Right-click for more. To follow one request, choose it in the flow menu.",
        parent,
    ).withHeader("Reading the map")

    init {
        toolbar.targetComponent = this
        search.textEditor.emptyText.text = "Find"
        search.textEditor.columns = 6
        search.addDocumentListener(object : DocumentAdapter() {
            override fun textChanged(event: DocumentEvent) {
                found = 0
                showFound()
            }
        })
        search.textEditor.addKeyListener(object : KeyAdapter() {
            override fun keyPressed(event: KeyEvent) {
                if (event.keyCode != KeyEvent.VK_ENTER) return
                found += if (event.isShiftDown) -1 else 1
                showFound()
            }
        })
        center.add(view.component, "map")
        center.add(message, "message")
        val controls = JPanel(BorderLayout()).apply {
            add(toolbar.component, BorderLayout.CENTER)
            add(search, BorderLayout.EAST)
        }
        add(JPanel(BorderLayout()).apply {
            add(controls, BorderLayout.NORTH)
            add(JPanel(BorderLayout()).apply {
                add(staleBar, BorderLayout.NORTH)
                add(explainBar, BorderLayout.SOUTH)
            }, BorderLayout.CENTER)
        }, BorderLayout.NORTH)
        add(center, BorderLayout.CENTER)
        add(summary, BorderLayout.SOUTH)
        service.attach(this)
        // The project outlives a window that is closed for good.
        Disposer.register(parent) { service.detach(this) }
    }

    /** Goes to the match, wrapping round at either end. */
    private fun showFound() {
        val matches = countFound()
        if (matches.isNotEmpty()) service.reveal(matches[Math.floorMod(found, matches.size)])
    }

    private fun countFound(): List<String> {
        val matches = service.find(search.text)
        search.textEditor.toolTipText = if (search.text.isBlank()) null else "${matches.size} found. Enter goes to the next."
        search.textEditor.foreground = if (matches.isEmpty() && search.text.isNotBlank()) JBUI.CurrentTheme.Label.errorForeground() else UIUtil.getTextFieldForeground()
        return matches
    }

    override fun mapChanged(projection: Projection, fresh: Boolean) {
        view.show(projection.picture, fresh)
        val others = service.otherRepositories()
        summary.text = (service.progress.takeIf { it.total > 0 }?.let { "$it · " }.orEmpty()) + projection.summary + if (others > 0) " · $others other Git ${if (others == 1) "repository" else "repositories"} not shown" else ""
        cards.show(center, "map")
        if (fresh) countFound()
        tip.show(toolbar.component, GotItTooltip.BOTTOM_LEFT)
    }

    override fun select(id: String) = view.select(id)

    override fun messageShown(text: String) {
        message.text = "<html><div style='text-align: center'>${StringUtil.escapeXmlEntities(text)}</div></html>"
        summary.text = ""
        cards.show(center, "message")
    }

    override fun stateChanged() {
        staleBar.isVisible = service.stale
        explainBar.update()
        toolbar.updateActionsAsync()
    }
}
