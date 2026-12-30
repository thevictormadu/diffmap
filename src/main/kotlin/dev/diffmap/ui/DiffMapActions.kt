package dev.diffmap.ui

import com.intellij.icons.AllIcons
import com.intellij.ide.DataManager
import com.intellij.openapi.actionSystem.ActionGroup
import com.intellij.openapi.actionSystem.ActionUpdateThread
import com.intellij.openapi.actionSystem.AnAction
import com.intellij.openapi.actionSystem.AnActionEvent
import com.intellij.openapi.actionSystem.CommonDataKeys
import com.intellij.openapi.actionSystem.DataContext
import com.intellij.openapi.actionSystem.DefaultActionGroup
import com.intellij.openapi.actionSystem.KeepPopupOnPerform
import com.intellij.openapi.actionSystem.Separator
import com.intellij.openapi.actionSystem.ToggleAction
import com.intellij.openapi.actionSystem.ex.ActionUtil
import com.intellij.openapi.actionSystem.ex.ComboBoxAction
import com.intellij.openapi.project.DumbAwareAction
import com.intellij.openapi.ui.popup.JBPopupFactory
import com.intellij.openapi.util.text.StringUtil
import com.intellij.ui.awt.RelativePoint
import dev.diffmap.analysis.MAX_FLOW_MEMBERS
import dev.diffmap.model.MapFlow
import dev.diffmap.analysis.MAX_SHOWN_CALLERS
import dev.diffmap.analysis.canMap
import dev.diffmap.changes.Scope
import dev.diffmap.model.MemberKind
import dev.diffmap.model.Status
import dev.diffmap.view.GroupBy
import dev.diffmap.view.canBeExplained
import dev.diffmap.view.unchangedRow
import dev.diffmap.view.Toggles
import dev.diffmap.view.count
import javax.swing.Icon
import javax.swing.JComponent

/** In the Commit view, with a shortcut. */
class MapChangesAction : DumbAwareAction() {
    override fun getActionUpdateThread() = ActionUpdateThread.BGT

    override fun update(event: AnActionEvent) {
        event.presentation.isEnabledAndVisible = event.project != null
    }

    override fun actionPerformed(event: AnActionEvent) {
        DiffMapService.of(event.project ?: return).mapChanges(Scope.Uncommitted)
    }
}

/** In the editor's right-click menu, with a shortcut. */
class MapFromCaretAction : DumbAwareAction() {
    override fun getActionUpdateThread() = ActionUpdateThread.BGT

    override fun update(event: AnActionEvent) {
        event.presentation.isEnabledAndVisible = event.project != null && event.getData(CommonDataKeys.EDITOR) != null &&
            event.getData(CommonDataKeys.VIRTUAL_FILE)?.let { canMap(it.path) } == true
    }

    override fun actionPerformed(event: AnActionEvent) {
        DiffMapService.of(event.project ?: return).mapFromCaret()
    }
}

private class Do(text: String, icon: Icon? = null, private val enabled: () -> Boolean = { true }, private val run: () -> Unit) :
    DumbAwareAction(text, null, icon) {
    override fun getActionUpdateThread() = ActionUpdateThread.EDT
    override fun update(event: AnActionEvent) {
        event.presentation.isEnabled = enabled()
    }

    override fun actionPerformed(event: AnActionEvent) = run()
}

private class Check(text: String, private val get: () -> Boolean, private val set: (Boolean) -> Unit) : ToggleAction(text) {
    init {
        // The menu stays open, so several can be set at once.
        templatePresentation.keepPopupOnPerform = KeepPopupOnPerform.Always
    }

    override fun getActionUpdateThread() = ActionUpdateThread.EDT
    override fun isSelected(event: AnActionEvent) = get()
    override fun setSelected(event: AnActionEvent, state: Boolean) = set(state)
}

/** One choice out of several, so the menu closes. [details] are shown fainter, after the name. */
internal class Pick(text: String, private val get: () -> Boolean, details: String? = null, private val enabled: () -> Boolean = { true }, private val set: () -> Unit) : ToggleAction() {
    init {
        templatePresentation.setText(text, false) // An underscore in a name is not a shortcut key.
        templatePresentation.keepPopupOnPerform = KeepPopupOnPerform.Never
        templatePresentation.putClientProperty(ActionUtil.SECONDARY_TEXT, details)
    }

    override fun getActionUpdateThread() = ActionUpdateThread.EDT
    override fun isSelected(event: AnActionEvent) = get()
    override fun setSelected(event: AnActionEvent, state: Boolean) = set()
    override fun update(event: AnActionEvent) {
        super.update(event)
        event.presentation.isEnabled = enabled()
    }
}

private class Dropdown(
    private val text: () -> String, private val room: Room, private val visible: () -> Boolean = { true }, private val hint: String? = null, private val items: () -> List<AnAction>,
) : ComboBoxAction() {
    override fun getActionUpdateThread() = ActionUpdateThread.EDT
    override fun update(event: AnActionEvent) {
        val full = text()
        val shown = shorten(full, room.nameLength)
        event.presentation.setText(shown, false)
        event.presentation.isVisible = visible()
        event.presentation.description = listOfNotNull(full.takeIf { it != shown }, hint).joinToString(". ").ifEmpty { null }
    }

    override fun createPopupActionGroup(button: JComponent, context: DataContext) = DefaultActionGroup(items())

    /** What cannot be chosen yet is grey, so it can still be found. */
    override fun shouldShowDisabledActions() = true
}

internal fun shorten(name: String, length: Int): String = StringUtil.shortenTextWithEllipsis(name, length, 0, true)

private const val FLOW_HINT = "Flow from code: the likely path from reading the code, not a recorded run"

private const val SHORT_LIST = 3

/** Choosing a flow numbers its steps and shows only those. */
private fun flowItems(service: DiffMapService): List<AnAction> {
    val model = service.model ?: return emptyList()
    if (!model.flowsSearched) return listOf(Do(if (service.busy) "Looking for Flows…" else "Find Entry Points", enabled = { !service.busy }) { service.findEntryPoints() })
    // A short list needs no suggestion.
    val first = if (model.flows.size > SHORT_LIST) service.whereToStart else emptyList()
    fun item(flow: MapFlow, left: Int? = null): AnAction {
        val counts = listOfNotNull(
            count(flow.steps.size, "step"), left?.let { "$it left to look hard at" } ?: flow.lookHard.takeIf { it > 0 }?.let { "$it to look hard at" },
            flow.notFollowed.takeIf { it > 0 }?.let { "${count(it, "call")} not followed" },
        )
        return Pick(flow.label, { service.options.flow == flow.id }, counts.joinToString(", ")) { service.chooseFlow(flow.id) }
    }
    val more = if (model.flowsComplete) emptyList() else listOf(Do("There May Be More: the Search Stops After $MAX_FLOW_MEMBERS Methods", enabled = { false }) { })
    val start = if (first.isEmpty()) emptyList() else listOf(Separator.create("Where to start")) + first.map { item(it.flow, it.left) }
    val others = model.flows - first.map { it.flow }.toSet()
    return listOf(Pick("All Flows", { service.options.flow == null }) { service.chooseFlow(null) }) + start + Separator.create("Flow from code") + others.map { item(it) } + more
}

/** In the menu of the tool window, because these are needed rarely. */
internal fun createWindowMenu(service: DiffMapService): ActionGroup = DefaultActionGroup(
    Do("Turn Off Explanations for This Project", enabled = { service.offersExplanations }) { service.turnExplanationsOff() },
    Do("Stop Starting Automatically in This Project", enabled = { service.isAutomatic }) { service.stopAutomatic() },
    Do("Forget This Project’s Explanations") { service.forgetExplanations() },
    Do("DiffMap Settings…") { service.openSettings() },
)

/** The buttons on the right always stay in sight. When space is tight, the menus on the left are shortened. */
internal interface Room {
    /** How many letters the name of a menu may have. */
    val nameLength: Int
}

private fun scopeName(service: DiffMapService) = when ((service.start as? Start.Changes)?.scope) {
    Scope.Uncommitted -> "All uncommitted"
    Scope.Staged -> "Staged only"
    is Scope.Branch -> "This branch" + service.base?.let { " · $it" }.orEmpty()
    null -> "From caret"
}

private fun flowName(service: DiffMapService) = service.model?.flows?.firstOrNull { it.id == service.options.flow }?.label ?: "All flows"
private fun hasFlowMenu(service: DiffMapService) = service.model.let { it != null && (!it.flowsSearched || it.flows.isNotEmpty()) }

/** The names of the menus on the left, in full. */
internal fun menuNames(service: DiffMapService): List<String> =
    listOfNotNull(scopeName(service), flowName(service).takeIf { hasFlowMenu(service) }, service.progress.short.takeIf { service.progress.total > 0 })

/** On the left: what the map shows. */
internal fun createMenus(service: DiffMapService, room: Room): ActionGroup {
    fun scope() = (service.start as? Start.Changes)?.scope
    fun branch() = scope() as? Scope.Branch
    val from = Dropdown({ scopeName(service) }, room) {
        val scopes = listOf(
            Pick("All Uncommitted", { scope() == Scope.Uncommitted }) { service.mapChanges(Scope.Uncommitted) },
            Pick("Staged Only", { scope() == Scope.Staged }) { service.mapChanges(Scope.Staged) },
            Pick("This Branch", { scope() is Scope.Branch }) { service.mapChanges(Scope.Branch()) },
            Pick("From Caret", { scope() == null }) { service.mapFromCaret() },
        )
        val inDiff = Check("Open Code in the Diff", { service.opensInDiff }) { service.opensInDiff = it }
        val name = when (scope()) {
            null -> return@Dropdown scopes
            Scope.Uncommitted -> "All uncommitted"
            Scope.Staged -> "Staged only"
            is Scope.Branch -> "This branch"
        }
        val branch = branch() ?: return@Dropdown scopes + Separator.create(name) + inDiff
        scopes + Separator.create(name) + inDiff +
            Check("Include Uncommitted Work", { branch()?.includeUncommitted ?: true }) { service.mapChanges(Scope.Branch(service.base, it)) } +
            Separator.create("Compare with") +
            service.branches.map { name -> Pick(name, { name == service.base }) { service.mapChanges(Scope.Branch(name, branch.includeUncommitted)) } }
    }
    val flow = Dropdown({ flowName(service) }, room, { hasFlowMenu(service) }, FLOW_HINT) { flowItems(service) }
    // The line below the map says it in full.
    val review = Dropdown({ service.progress.short }, room, { service.progress.total > 0 }, "How many changes you have reviewed, and what is left") {
        listOf(
            Do("Next to Review", enabled = { service.progress.run { done < total } }) { service.nextToReview() },
            Pick("Since My Last Review", { service.options.since != null }, "only what is new or different", { service.options.since != null || service.hasChangedSince }) {
                service.showSinceLastReview(service.options.since == null)
            },
            Separator.create(),
            Do("Compare with the Task…", enabled = { service.canCompare }) { service.compareWithTask() },
            Do("Show the Last Comparison", enabled = { service.taskResult != null }) { service.showLastComparison() },
        )
    }
    // Back comes last, so that nothing moves when it appears.
    val back = object : DumbAwareAction("Back", "Go back to the map before this one", AllIcons.Actions.Back) {
        override fun getActionUpdateThread() = ActionUpdateThread.EDT
        override fun update(event: AnActionEvent) {
            event.presentation.isVisible = service.canGoBack
        }

        override fun actionPerformed(event: AnActionEvent) = service.back()
    }
    return DefaultActionGroup(from, flow, review, back)
}

/** On the right: what can be done with it. */
internal fun createButtons(service: DiffMapService, find: AnAction): ActionGroup {
    fun toggles(change: Toggles.() -> Toggles) = service.change { it.copy(toggles = it.toggles.change()) }

    val refresh = object : DumbAwareAction() {
        override fun getActionUpdateThread() = ActionUpdateThread.EDT
        override fun update(event: AnActionEvent) {
            event.presentation.icon = if (service.busy) AllIcons.Actions.Suspend else AllIcons.Actions.Refresh
            event.presentation.text = if (service.busy) "Stop" else "Refresh"
        }

        override fun actionPerformed(event: AnActionEvent) = if (service.busy) service.cancel() else service.refresh()
    }
    val groups = listOf("Package" to GroupBy.PACKAGE, "Layer" to GroupBy.LAYER, "Module" to GroupBy.MODULE, "None" to GroupBy.NONE)
    val view = DefaultActionGroup(
        listOf(
            Separator.create("Show"),
            Check("Constructors", { service.options.toggles.constructors }) { on -> toggles { copy(constructors = on) } },
            Check("Fields", { service.options.toggles.fields }) { on -> toggles { copy(fields = on) } },
            Check("Getters and Setters", { service.options.toggles.accessors }) { on -> toggles { copy(accessors = on) } },
            Check("Tests", { service.options.tests }) { on -> service.change { it.copy(tests = on) } },
            Check("Unchanged Methods", { service.options.unchangedMethods }) { on -> service.change { it.copy(unchangedMethods = on) } },
            Check("Only This Flow", { service.options.onlyFlow }) { on -> service.showOnlyFlow(on) },
            Separator.create("Group by"),
        ) + groups.map { (name, by) -> Pick(name, { service.groupBy == by }) { service.groupBy = by } },
    ).apply {
        isPopup = true
        templatePresentation.text = "View"
        templatePresentation.description = "What is shown, and how it is grouped"
        templatePresentation.icon = AllIcons.Actions.Show
    }
    // A kept summary can always be read. Only asking for one has conditions.
    val summary = object : DumbAwareAction(AllIcons.Toolwindows.Documentation) {
        override fun getActionUpdateThread() = ActionUpdateThread.EDT
        override fun update(event: AnActionEvent) {
            val kept = service.summary()
            val reason = if (kept == null) service.whyNotSummary() else null
            event.presentation.isVisible = service.offersInMenus
            event.presentation.isEnabled = reason == null
            event.presentation.text = if (kept == null) "Summarise the Change with AI" else if (kept.outOfDate) "Summary of the Change (Out of Date)" else "Summary of the Change"
            event.presentation.description = reason
        }

        override fun actionPerformed(event: AnActionEvent) = service.openSummary()
    }
    return DefaultActionGroup(summary, refresh, view, find)
}

/** In the title bar of the tool window. */
internal class ExpandAction(private val service: DiffMapService) : DumbAwareAction() {
    override fun getActionUpdateThread() = ActionUpdateThread.EDT
    override fun update(event: AnActionEvent) {
        event.presentation.icon = if (service.expanded) AllIcons.General.CollapseComponent else AllIcons.General.ExpandComponent
        event.presentation.text = if (service.expanded) "Shrink" else "Expand"
    }

    override fun actionPerformed(event: AnActionEvent) = service.toggleExpanded()
}

/** The menu of a row that stands for several methods. */
internal fun showRowMenu(service: DiffMapService, id: String, at: RelativePoint) {
    val row = service.rowOf(id) ?: return
    show(DefaultActionGroup(Do((if (row.folded == true) "Show " else "Hide ") + row.label.titled()) { service.toggle(id) }), at)
}

/** `12 unchanged methods` as it is written in a menu. */
private fun String.titled() = split(' ').joinToString(" ") { it.replaceFirstChar(Char::uppercase) }

private fun show(group: DefaultActionGroup, at: RelativePoint) = JBPopupFactory.getInstance().createActionGroupPopup(
    null, group, DataManager.getInstance().getDataContext(at.component), JBPopupFactory.ActionSelectionAid.SPEEDSEARCH, true,
).show(at)

/** Explains with AI. While it cannot be used, it stays in the menu and its tooltip says why. */
internal class Explain(text: String, private val whyNot: () -> String?, private val run: () -> Unit) : DumbAwareAction(text) {
    override fun getActionUpdateThread() = ActionUpdateThread.EDT
    override fun update(event: AnActionEvent) {
        val reason = whyNot()
        event.presentation.isEnabled = reason == null
        event.presentation.description = reason
    }

    override fun actionPerformed(event: AnActionEvent) = run()
}

/** What can be explained: the method [id], and the whole view. */
internal fun explainItems(service: DiffMapService, id: String? = null): List<Explain> = if (!service.offersInMenus) emptyList() else listOfNotNull(
    id?.let { Explain("Explain Only This Method", { service.whyNotMethod(it) }) { service.explainOnly(it) } },
    Explain(service.explainText(), service::whyNotView, service::explainView),
)

/** The menu of an empty part of the map. */
internal fun showEmptyMenu(service: DiffMapService, at: RelativePoint) {
    val items = explainItems(service)
    if (service.model != null && items.isNotEmpty()) show(DefaultActionGroup(items), at)
}

/** The menu of a method or a class on the map. */
internal fun showMapMenu(service: DiffMapService, id: String, at: RelativePoint) {
    val member = service.member(id)
    val classId = member?.classId ?: id.takeIf(service::isClass) ?: return showEmptyMenu(service, at)
    val group = DefaultActionGroup()
    // What cannot be used now is left out.
    fun add(text: String, enabled: Boolean = true, run: () -> Unit) {
        if (enabled) group.add(Do(text, run = run))
    }
    val gone = member?.status == Status.DELETED
    if (!gone) group.add(Do("Open Code") { service.openCode(id, focus = true) })
    add("Show Before and After", service.hasDifference(id)) { service.showDifference(id) }
    service.reviewed(id)?.let { done -> group.add(Do(if (done) "Mark as Not Reviewed" else "Mark as Reviewed") { service.toggleReviewed(id) }) }
    if (member != null && !gone) {
        val callable = member.kind == MemberKind.METHOD || member.kind == MemberKind.CONSTRUCTOR
        group.addSeparator()
        if (member.kind != MemberKind.FIELD) group.add(Do("Start from Here") { service.startFrom(id) })
        if (callable) group.add(Do("Walk from Here") { service.walkFrom(id) })
        add("Add Its Callers", !member.callersShown && member.callerCount != 0 || service.offersCallers(id)) {
            if ((member.callerCount ?: 0) > MAX_SHOWN_CALLERS) service.listCallers(id, at) else service.showCallers(id, at)
        }
        if (callable) add("Add What It Calls", !member.calleesShown || service.offersCallees(id)) { service.showCallees(id, at) }
        for (callers in listOf(true, false)) service.hiddenAround(id, callers)?.let { hidden ->
            val what = if (callers) "Callers" else "Calls"
            group.add(Do(if (hidden.shown) "Hide Its ${hidden.label.removePrefix("Hide ")} Hidden $what Again" else "Show Its ${hidden.label.removeSuffix(" hidden")} Hidden $what") { service.toggleHidden(id, callers) })
        }
        if (member.implementationCount > 1) {
            add("Add Its ${member.implementationCount} Implementations", !member.implementationsShown) { service.showImplementations(id) }
        }
    }
    explainItems(service, id.takeIf { member?.canBeExplained() == true }).takeIf { it.isNotEmpty() }?.let {
        group.addSeparator()
        group.addAll(it)
    }
    group.addSeparator("Show in this class")
    if (service.hiddenChanges(classId)) group.add(Do("Hidden Changes") { service.showHiddenChanges(classId) })
    service.rowOf(unchangedRow(classId))?.let { row -> group.add(Check(row.label.titled(), { service.rowOf(row.id)?.folded == false }) { service.toggle(row.id) }) }
    fun toggles() = service.options.togglesOf(classId)
    group.add(Check("Constructors", { toggles().constructors }) { service.setClassToggles(classId, toggles().copy(constructors = it)) })
    group.add(Check("Fields", { toggles().fields }) { service.setClassToggles(classId, toggles().copy(fields = it)) })
    group.add(Check("Getters and Setters", { toggles().accessors }) { service.setClassToggles(classId, toggles().copy(accessors = it)) })
    add("Same as the Rest of the Map", classId in service.options.classToggles) { service.setClassToggles(classId, null) }
    show(group, at)
}
