package dev.diffmap.ui

import com.intellij.openapi.actionSystem.ActionUpdateThread
import com.intellij.openapi.actionSystem.AnActionEvent
import com.intellij.openapi.actionSystem.CustomShortcutSet
import com.intellij.openapi.actionSystem.PlatformCoreDataKeys
import com.intellij.openapi.project.DumbAwareAction
import com.intellij.ui.JBColor
import com.intellij.ui.components.ActionLink
import com.intellij.ui.components.JBCheckBox
import com.intellij.ui.components.JBLabel
import com.intellij.util.ui.JBUI
import com.intellij.util.ui.UIUtil
import com.intellij.util.ui.WrapLayout
import dev.diffmap.view.count
import dev.diffmap.walk.Stop
import java.awt.Component
import java.awt.FlowLayout
import java.awt.Font
import java.awt.event.ComponentAdapter
import java.awt.event.ComponentEvent
import java.awt.event.KeyEvent
import javax.swing.BoxLayout
import javax.swing.JButton
import javax.swing.JComponent
import javax.swing.JPanel
import javax.swing.KeyStroke
import javax.swing.text.JTextComponent

/** How many methods on the way are listed before the ones in the middle are only counted. */
private const val MAX_CRUMBS = 7

/** What can be pressed during a walk. The keys work anywhere in the window, except where text is typed. */
internal enum class Press(val text: String, val key: Int, val does: String, val enabled: (Walking) -> Boolean, val run: (DiffMapService) -> Unit) {
    NEXT("Next", KeyEvent.VK_N, "Go into the next call, or back to the caller and into the call after this one", { it.canGoOn }, { it.walkNext() }),
    SKIP("Skip", KeyEvent.VK_S, "Leave out the rest of this method, and go on with the caller’s next call", { it.canSkip }, { it.walkSkip() }),
    OUT("Out", KeyEvent.VK_O, "Go back to the caller and stop there", { it.canGoOut }, { it.walkOut() }),
    BACK("Back", KeyEvent.VK_B, "Undo the last press", { it.canGoBack }, { it.walkBack() }),
    END("End", KeyEvent.VK_ESCAPE, "End the walk and restore the map", { true }, { if (it.lookingUp) it.cancelLookup() else it.endWalk() });

    val keyName get() = if (this == END) "Esc" else KeyEvent.getKeyText(key)
}

/** The controls of a walk where the map has no place for them. Hidden without a walk. */
internal class WalkBar(private val service: DiffMapService) : JPanel() {
    private val buttons = Press.entries.associateWith { press ->
        JButton("${press.text} (${press.keyName})").apply {
            toolTipText = press.does
            // The map keeps the keyboard. Tab still reaches the buttons.
            isRequestFocusEnabled = false
            addActionListener { press.run(service) }
        }
    }
    private val follow = JBCheckBox("Follow in editor").apply {
        toolTipText = "Open each call in the editor"
        isRequestFocusEnabled = false
        addActionListener { service.followInEditor(isSelected) }
    }
    private val way = row()
    private val choices = row()
    private val status = WrappingText().apply { border = JBUI.Borders.empty(2, 8) }
    private val explanation = WrappingText().apply {
        border = JBUI.Borders.empty(2, 8, 4, 8)
        foreground = UIUtil.getContextHelpForeground()
    }

    init {
        layout = BoxLayout(this, BoxLayout.Y_AXIS)
        border = JBUI.Borders.merge(JBUI.Borders.empty(4, 0), JBUI.Borders.customLineTop(JBColor.border()), true)
        val controls = row()
        buttons.values.forEach(controls::add)
        controls.add(follow)
        for (part in listOf(controls, way, status, choices, explanation)) add(part.apply { alignmentX = Component.LEFT_ALIGNMENT })
        // How many lines a row needs depends on the width.
        addComponentListener(object : ComponentAdapter() {
            private var before = 0
            override fun componentResized(event: ComponentEvent) {
                if (width == before) return
                before = width
                revalidate()
            }
        })
        update()
    }

    private fun row() = JPanel(WrapLayout(FlowLayout.LEFT, JBUI.scale(4), JBUI.scale(2))).apply {
        isOpaque = false
        border = JBUI.Borders.empty(0, 4)
    }

    /** N, S, O, B, Esc, and the numbers of what is offered to choose from. */
    fun registerKeys(component: JComponent) {
        fun key(code: Int, enabled: (Walking) -> Boolean, stops: Boolean = false, run: () -> Unit) = object : DumbAwareAction() {
            override fun getActionUpdateThread() = ActionUpdateThread.EDT
            override fun update(event: AnActionEvent) {
                val typing = (event.getData(PlatformCoreDataKeys.CONTEXT_COMPONENT) as? JTextComponent)?.isEditable == true
                event.presentation.isEnabled = !typing && if (service.lookingUp) stops else service.walking?.let(enabled) == true
            }

            override fun actionPerformed(event: AnActionEvent) = run()
        }.registerCustomShortcutSet(CustomShortcutSet(KeyStroke.getKeyStroke(code, 0)), component)
        for (press in Press.entries) key(press.key, press.enabled, stops = press == Press.END) { press.run(service) }
        for (i in 0..8) key(KeyEvent.VK_1 + i, { it.options.size > i }) { service.walking?.options?.getOrNull(i)?.let { service.walkChoose(it.first) } }
    }

    /** [onMap] says that the map shows the controls itself. */
    fun update(onMap: Boolean = false) {
        val walking = service.walking.takeIf { !onMap }
        val waiting = service.lookingUp && !onMap
        isVisible = walking != null || waiting
        buttons.getValue(Press.END).apply {
            text = if (waiting) "Cancel (Esc)" else "End (Esc)"
            toolTipText = if (waiting) CANCEL else Press.END.does
        }
        if (waiting) {
            buttons.forEach { (press, button) -> button.isEnabled = press == Press.END }
            status.text = LOOKING_UP
            if (walking == null) for (part in listOf(way, choices, explanation)) part.isVisible = false
            revalidate()
            repaint()
            return
        }
        if (walking == null) return
        way.isVisible = true
        val stop = walking.stop
        buttons.forEach { (press, button) -> button.isEnabled = press.enabled(walking) }
        follow.isSelected = service.followsInEditor
        way.removeAll()
        crumbs(stop.path.size).forEachIndexed { i, places ->
            if (i > 0) way.add(JBLabel("›"))
            val names = places.map { service.nameOf(stop.path[it]) }
            val place = places.last()
            way.add(when {
                places.size > 1 -> JBLabel("${places.size} more").apply { toolTipText = names.joinToString(", ") }
                place == stop.path.lastIndex -> JBLabel(brief(names.single())).apply { font = font.deriveFont(Font.BOLD) }
                else -> ActionLink(brief(names.single())) { service.walkTo(place) }.apply { toolTipText = "Return to ${names.single()}" }
            })
        }
        status.text = describe(stop, service::nameOf)
        choices.removeAll()
        walking.options.forEachIndexed { i, (id, name) -> choices.add(ActionLink(if (i < 9) "${i + 1}. $name" else name) { service.walkChoose(id) }) }
        choices.isVisible = walking.options.isNotEmpty()
        explanation.text = service.explanationOf(stop.id)?.sentence().orEmpty()
        explanation.isVisible = explanation.text.isNotEmpty()
        revalidate()
        repaint()
    }
}

/** The same for the map, in fewer words. */
internal fun DiffMapService.walkCard(): WalkCard? {
    val walking = walking ?: return if (lookingUp) WalkCard(emptyList(), LOOKING_UP, 0, LOOKING_UP, emptyList(), cancelOnly(), followsInEditor, null, waiting = true) else null
    val stop = walking.stop
    return WalkCard(
        way = crumbs(stop.path.size).map { places ->
            val names = places.map { nameOf(stop.path[it]) }
            val place = places.last()
            when {
                places.size > 1 -> Crumb("${places.size} more", names.joinToString("\n"), null)
                place == stop.path.lastIndex -> Crumb(brief(names.single()), names.single(), null)
                else -> Crumb(brief(names.single()), "Return to ${names.single()}", "$place")
            }
        },
        place = if (lookingUp) LOOKING_UP else inShort(stop, ::nameOf),
        notEntered = stop.passed + stop.outside + stop.library + stop.unresolved,
        details = describe(stop, ::nameOf).split(" · ").joinToString("\n"),
        options = walking.options.mapIndexed { i, (id, name) -> Crumb(if (i < 9) "${i + 1}. $name" else name, name, id) },
        buttons = if (lookingUp) cancelOnly() else Press.entries.map { WalkButton(it.name, "${it.text}: ${it.does.replaceFirstChar(Char::lowercase)} (${it.keyName})", it.enabled(walking)) },
        following = followsInEditor,
        explanation = explanationOf(stop.id),
        waiting = lookingUp,
    )
}

private const val LOOKING_UP = "Looking up the calls…"
private const val CANCEL = "Stop looking, and stay here"

private fun cancelOnly() = Press.entries.map { WalkButton(it.name, if (it == Press.END) "Cancel: ${CANCEL.replaceFirstChar(Char::lowercase)} (Esc)" else it.text, it == Press.END) }

/** What is needed at every step. The rest is in [describe]. */
internal fun inShort(stop: Stop, nameOf: (String) -> String): String {
    val choice = stop.choice
    return when {
        stop.ended -> "The end"
        choice != null -> "Which ${choice.called.joinToString(" or ") { brief(nameOf(it)) }} runs?"
        else -> listOfNotNull(
            stop.backIn?.let { "back in ${brief(nameOf(it))}" }, if (stop.call == null) "Start" else "call ${stop.call} of ${stop.of}", stop.context,
            "already on the way".takeIf { stop.again },
        ).joinToString(" · ").replaceFirstChar(Char::uppercase)
    }
}

/** `create` of `OrderController.create()`. The handler of a route has no other name than that. */
internal fun brief(name: String) = if (' ' in name) name else name.substringBefore('(').substringAfterLast('.')

/** The places on the way here, one by one. In a long way, those in the middle are together. */
internal fun crumbs(size: Int): List<List<Int>> =
    if (size <= MAX_CRUMBS) (0 until size).map { listOf(it) }
    else listOf(listOf(0)) + listOf((1 until size - 4).toList()) + (size - 4 until size).map { listOf(it) }

/** Where the walk is, and everything it did not go into. */
internal fun describe(stop: Stop, nameOf: (String) -> String): String {
    val choice = stop.choice
    val where = when {
        stop.ended -> listOf("The end: every ${if (stop.outside > 0) "call in this flow" else "call"} from ${nameOf(stop.id)} has been walked")
        choice != null -> listOfNotNull(
            "Which one runs for ${choice.called.joinToString(" or ", transform = nameOf)}?", choice.context, "line ${choice.line}".takeIf { choice.line > 0 },
            "${choice.unknown} more cannot be shown".takeIf { choice.unknown > 0 }, "${choice.notOffered} more only in tests".takeIf { choice.notOffered > 0 },
            "${choice.outside} more outside this flow".takeIf { choice.outside > 0 },
        )
        else -> listOfNotNull(
            stop.backIn?.let { "back in ${brief(nameOf(it))}" },
            if (stop.call == null) "Start" else "call ${stop.call} of ${stop.of}", stop.context, stop.line?.takeIf { it > 0 }?.let { "line $it" },
            stop.through?.let { "through ${nameOf(it)}" }, "${stop.notOffered} more only in tests".takeIf { stop.notOffered > 0 },
            "${stop.othersOutside} more outside this flow".takeIf { stop.othersOutside > 0 },
            "already on the way here, so not gone into again".takeIf { stop.again },
        )
    }
    val passed = listOfNotNull(
        stop.passed.takeIf { it > 0 }?.let { "${count(it, "call")} to what the view hides" },
        stop.outside.takeIf { it > 0 }?.let { "${count(it, "call")} outside this flow" },
        stop.library.takeIf { it > 0 }?.let { count(it, "library call") },
        stop.unresolved.takeIf { it > 0 }?.let { count(it, "unresolved call") },
    )
    return (where + listOfNotNull(passed.takeIf { it.isNotEmpty() }?.joinToString(", ", prefix = "not gone into here: ")) + "Likely path, from code")
        .joinToString(" · ").replaceFirstChar(Char::uppercase)
}
