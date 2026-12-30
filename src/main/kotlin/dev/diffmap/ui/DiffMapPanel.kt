package dev.diffmap.ui

import com.intellij.openapi.Disposable
import com.intellij.icons.AllIcons
import com.intellij.openapi.actionSystem.ActionManager
import com.intellij.openapi.actionSystem.ActionUpdateThread
import com.intellij.openapi.actionSystem.AnActionEvent
import com.intellij.openapi.actionSystem.CommonShortcuts
import com.intellij.openapi.project.DumbAwareAction
import com.intellij.openapi.util.Disposer
import com.intellij.openapi.util.text.StringUtil
import com.intellij.ui.DocumentAdapter
import com.intellij.ui.EditorNotificationPanel
import com.intellij.ui.GotItTooltip
import com.intellij.ui.JBColor
import com.intellij.ui.SearchTextField
import com.intellij.ui.components.ActionLink
import com.intellij.ui.components.JBLabel
import com.intellij.util.ui.JBUI
import com.intellij.util.ui.UIUtil
import dev.diffmap.view.Projection
import dev.diffmap.view.count
import java.awt.BorderLayout
import java.awt.CardLayout
import java.awt.FlowLayout
import java.awt.event.ComponentAdapter
import java.awt.event.ComponentEvent
import java.awt.event.FocusAdapter
import java.awt.event.FocusEvent
import java.awt.event.KeyAdapter
import java.awt.event.KeyEvent
import javax.swing.JPanel
import javax.swing.SwingConstants
import javax.swing.event.DocumentEvent

/** The tool window: controls above, the map in the middle, and below it a count of everything that is not shown. */
internal class DiffMapPanel(private val service: DiffMapService, parent: Disposable) : JPanel(BorderLayout()), DiffMapListener, Room {
    private val view = createMapView(parent, service)
    private val toolbar = ActionManager.getInstance().createActionToolbar("DiffMap", createMenus(service, this), true)
    private val search = SearchTextField(false)

    /** Gives way to the text box while that is open. */
    private val find = object : DumbAwareAction("Find", "Find a name on the map", AllIcons.Actions.Search) {
        override fun getActionUpdateThread() = ActionUpdateThread.EDT
        override fun update(event: AnActionEvent) {
            event.presentation.isEnabled = service.model != null
            event.presentation.isVisible = !search.isVisible
        }

        override fun actionPerformed(event: AnActionEvent) = showFind(true)
    }
    private val buttons = ActionManager.getInstance().createActionToolbar("DiffMap", createButtons(service, find), true)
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
    private val loadBar = EditorNotificationPanel(EditorNotificationPanel.Status.Warning).apply { isVisible = false }
    private val loadLink = loadBar.createActionLabel("Refresh") { service.refresh() }
    private val explainBar = ExplainBar(service)
    private val automaticBar = EditorNotificationPanel(EditorNotificationPanel.Status.Info).apply {
        createActionLabel("See What Is Sent") { service.agreeToAutomatic() }
        createActionLabel("Not for This Project") { service.stopAutomatic() }
        isVisible = false
    }
    private val workBar = WorkBar(service)
    private val walkBar = WalkBar(service)
    private val summary = StatusLine()
    /** What only showing a flow leaves out, with the way back. Below the map, because the flow menu above already names the flow. */
    private val flowText = WrappingText().apply { border = JBUI.Borders.empty(4, 8, 4, 12) }
    private val flowLink = ActionLink("") { suggested.let { if (it == null) service.chooseFlow(null) else service.chooseFlow(it) } }
    private var suggested: String? = null
    /** Says that a large map has arrows that are not drawn, or the way back when they are. */
    private val arrowText = JBLabel().apply { foreground = UIUtil.getContextHelpForeground() }
    private val arrowLink = ActionLink("") { service.change { it.copy(allArrows = !it.allArrows) } }
    private val arrowBar = JPanel(FlowLayout(FlowLayout.RIGHT, JBUI.scale(8), 0)).apply {
        border = JBUI.Borders.empty(4, 0)
        add(arrowText)
        add(arrowLink)
        isVisible = false
    }
    private val flowBar = JPanel(BorderLayout()).apply {
        border = JBUI.Borders.customLineTop(JBColor.border())
        add(flowText, BorderLayout.CENTER)
        add(JPanel(BorderLayout()).apply {
            isOpaque = false
            border = JBUI.Borders.empty(4, 0, 0, 8)
            add(flowLink, BorderLayout.NORTH)
        }, BorderLayout.EAST)
        isVisible = false
    }
    private var found = 0

    /** The IDE shows it once, and remembers when it has been read. */
    private val tip = GotItTooltip(
        "dev.diffmap.first.map",
        "Double-click a method to open its code, or click + to see who calls it and what it calls. Right-click for more. To follow one request, choose it in the flow menu.",
        parent,
    ).withHeader("Reading the map")
    private val explainTip = GotItTooltip(
        "dev.diffmap.explain", "Point at a method and click the bulb to explain it with AI. Right-click for one method only. You see what is sent before you agree to it.", parent,
    ).withHeader("Explanations")

    init {
        toolbar.targetComponent = this
        search.textEditor.emptyText.text = "Find"
        search.isVisible = false
        buttons.targetComponent = this
        object : DumbAwareAction() {
            override fun actionPerformed(event: AnActionEvent) {
                search.text = ""
                showFind(false)
                view.component.requestFocusInWindow()
            }
        }.registerCustomShortcutSet(CommonShortcuts.ESCAPE, search.textEditor)
        search.textEditor.addFocusListener(object : FocusAdapter() {
            override fun focusLost(event: FocusEvent) {
                if (!event.isTemporary && search.text.isBlank()) showFind(false)
            }
        })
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
        addComponentListener(object : ComponentAdapter() {
            override fun componentResized(event: ComponentEvent) = updateToolbars()
        })
        center.add(view.component, "map")
        center.add(message, "message")
        val controls = JPanel(BorderLayout()).apply {
            add(toolbar.component, BorderLayout.CENTER)
            add(JPanel(BorderLayout()).apply {
                add(buttons.component, BorderLayout.CENTER)
                add(search, BorderLayout.EAST)
            }, BorderLayout.EAST)
        }
        add(JPanel(BorderLayout()).apply {
            add(controls, BorderLayout.NORTH)
            add(JPanel(BorderLayout()).apply {
                add(loadBar, BorderLayout.NORTH)
                add(staleBar, BorderLayout.CENTER)
                add(JPanel(BorderLayout()).apply {
                    add(automaticBar, BorderLayout.NORTH)
                    add(explainBar, BorderLayout.SOUTH)
                }, BorderLayout.SOUTH)
            }, BorderLayout.CENTER)
        }, BorderLayout.NORTH)
        add(JPanel(BorderLayout()).apply {
            add(center, BorderLayout.CENTER)
            add(walkBar, BorderLayout.SOUTH)
        }, BorderLayout.CENTER)
        walkBar.registerKeys(this)
        add(JPanel(BorderLayout()).apply {
            add(flowBar, BorderLayout.NORTH)
            add(JPanel(BorderLayout()).apply {
                add(summary, BorderLayout.CENTER)
                add(arrowBar, BorderLayout.EAST)
            }, BorderLayout.CENTER)
            add(workBar, BorderLayout.SOUTH)
        }, BorderLayout.SOUTH)
        service.attach(this)
        // The project outlives a window that is closed for good.
        Disposer.register(parent) { service.detach(this) }
    }

    override val nameLength: Int
        get() = NAME_LENGTHS.first { length -> length == NAME_LENGTHS.last() || leftOver(menuNames(service).map { shorten(it, length) }) >= 0 }

    /** The width left when the menus have these names and every button is only an icon. */
    private fun leftOver(names: List<String>): Int {
        val icons = 3 + (if (service.offersInMenus) 1 else 0) + (if (search.isVisible) -1 else 0) + (if (service.canGoBack) 1 else 0)
        val find = if (search.isVisible) search.preferredSize.width else 0
        return width - find - JBUI.scale(icons * 26 + names.size * 40 + 24) - names.sumOf(::widthOf)
    }

    private fun widthOf(text: String) = getFontMetrics(JBUI.Fonts.label()).stringWidth(text)

    private fun updateToolbars() {
        toolbar.updateActionsAsync()
        buttons.updateActionsAsync()
    }

    private fun showFind(open: Boolean) {
        search.textEditor.columns = if (width < JBUI.scale(560)) 6 else 12
        search.isVisible = open
        updateToolbars()
        revalidate()
        if (open) search.textEditor.requestFocusInWindow()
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
        val left = "$others other Git ${if (others == 1) "repository" else "repositories"} not shown".takeIf { others > 0 }
        summary.show(listOfNotNull(projection.short, left), listOfNotNull(service.progress.takeIf { it.total > 0 }?.toString(), projection.summary, left))
        // On a map too large to draw every arrow, it helps to know where to begin.
        val first = service.whereToStart.firstOrNull()?.takeIf { service.options.flow == null && projection.picture.edges.any { edge -> edge.counted } }
        suggested = first?.flow?.id
        flowLink.text = if (first == null) "Show whole map" else "Show this flow"
        flowText.text = projection.flowNote ?: first?.let { "Where to start: ${it.flow.label} · ${it.left} left to look hard at" }.orEmpty()
        flowBar.isVisible = flowText.text.isNotEmpty()
        val all = service.options.allArrows
        arrowText.text = count(projection.tooMany, "arrow") + if (all) " drawn" else " shown as counts"
        arrowLink.text = if (all) "Show counts" else "Show all"
        arrowBar.isVisible = view.drawsArrows && projection.tooMany > 0
        cards.show(center, "map")
        if (fresh) countFound()
        view.offer(service.offer)
        // One at a time.
        if (tip.canShow()) tip.show(toolbar.component, GotItTooltip.BOTTOM_LEFT)
        else if (service.offer != null && explainTip.canShow()) explainTip.show(toolbar.component, GotItTooltip.BOTTOM_LEFT)
    }

    override fun select(id: String) = view.select(id)

    override fun messageShown(text: String) {
        message.text = "<html><div style='text-align: center'>${StringUtil.escapeXmlEntities(text)}</div></html>"
        summary.show(emptyList(), emptyList())
        flowBar.isVisible = false
        arrowBar.isVisible = false
        cards.show(center, "message")
    }

    override fun stateChanged() {
        staleBar.isVisible = service.stale
        val load = service.loadNote
        loadBar.isVisible = load != null
        loadBar.text = load?.text.orEmpty()
        loadLink.isVisible = load?.canRefresh == true
        view.component.accessibleContext.accessibleDescription = load?.text
        val question = service.automaticQuestion
        automaticBar.isVisible = question != null
        automaticBar.text = question.orEmpty()
        explainBar.update()
        workBar.update()
        walkBar.update(onMap = view.walk(service.walkCard()))
        view.offer(service.offer)
        updateToolbars()
    }
}

/** From names in full to the shortest that can still be told apart. */
private val NAME_LENGTHS = listOf(40, 30, 24, 20, 17, 14, 12, 10, 8)
