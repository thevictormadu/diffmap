package dev.codemap.ui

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
import dev.codemap.analysis.MAX_FLOW_MEMBERS
import dev.codemap.analysis.MAX_SHOWN_CALLERS
import dev.codemap.analysis.canMap
import dev.codemap.changes.Scope
import dev.codemap.model.MemberKind
import dev.codemap.model.Status
import dev.codemap.view.GroupBy
import dev.codemap.view.Toggles
import dev.codemap.view.count
import javax.swing.Icon
import javax.swing.JComponent

/** In the Commit view, with a shortcut. */
class MapChangesAction : DumbAwareAction() {
    override fun getActionUpdateThread() = ActionUpdateThread.BGT

    override fun update(event: AnActionEvent) {
        event.presentation.isEnabledAndVisible = event.project != null
    }

    override fun actionPerformed(event: AnActionEvent) {
        CodeMapService.of(event.project ?: return).mapChanges(Scope.Uncommitted)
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
        CodeMapService.of(event.project ?: return).mapFromCaret()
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
    private val text: () -> String, private val visible: () -> Boolean = { true }, private val hint: String? = null, private val items: () -> List<AnAction>,
) : ComboBoxAction() {
    override fun getActionUpdateThread() = ActionUpdateThread.EDT
    override fun update(event: AnActionEvent) {
        event.presentation.setText(text(), false)
        event.presentation.isVisible = visible()
        event.presentation.description = hint
    }

    override fun createPopupActionGroup(button: JComponent, context: DataContext) = DefaultActionGroup(items())

    /** What cannot be chosen yet is grey, so it can still be found. */
    override fun shouldShowDisabledActions() = true
}

private const val FLOW_HINT = "Flow from code: the likely path from reading the code, not a recorded run"

/** Choosing a flow numbers its steps and dims the rest. */
private fun flowItems(service: CodeMapService): List<AnAction> {
    val model = service.model ?: return emptyList()
    if (!model.flowsSearched) return listOf(Do(if (service.busy) "Looking for Flows…" else "Find Entry Points", enabled = { !service.busy }) { service.findEntryPoints() })
    val flows = model.flows.map { flow ->
        val counts = listOfNotNull(
            count(flow.steps.size, "step"), flow.lookHard.takeIf { it > 0 }?.let { "$it to look hard at" },
            flow.notFollowed.takeIf { it > 0 }?.let { "${count(it, "call")} not followed" },
        )
        Pick(flow.label, { service.options.flow == flow.id }, counts.joinToString(", ")) { service.chooseFlow(flow.id) }
    }
    val more = if (model.flowsComplete) emptyList() else listOf(Do("There May Be More: the Search Stops After $MAX_FLOW_MEMBERS Methods", enabled = { false }) { })
    return listOf(Pick("All Flows", { service.options.flow == null }) { service.chooseFlow(null) }, Separator.create("Flow from code")) + flows + more
}

/** In the menu of the tool window, because these are needed rarely. */
internal fun createWindowMenu(service: CodeMapService): ActionGroup = DefaultActionGroup(
    Do("Turn Off Explanations for This Project", enabled = { service.explanationsOn }) { service.turnExplanationsOff() },
    Do("Forget This Project’s Explanations") { service.forgetExplanations() },
    Do("Code Map Settings…") { service.openSettings() },
)

internal fun createToolbar(service: CodeMapService, zoom: (Zoom) -> Unit): ActionGroup {
    fun scope() = (service.start as? Start.Changes)?.scope
    fun branch() = scope() as? Scope.Branch
    fun toggles(change: Toggles.() -> Toggles) = service.change { it.copy(toggles = it.toggles.change()) }

    val from = Dropdown({
        when (scope()) {
            Scope.Uncommitted -> "All uncommitted"
            Scope.Staged -> "Staged only"
            is Scope.Branch -> "This branch"
            null -> "From caret"
        }
    }) {
        listOf(
            Pick("All Uncommitted", { scope() == Scope.Uncommitted }) { service.mapChanges(Scope.Uncommitted) },
            Pick("Staged Only", { scope() == Scope.Staged }) { service.mapChanges(Scope.Staged) },
            Pick("This Branch", { scope() is Scope.Branch }) { service.mapChanges(Scope.Branch()) },
            Pick("From Caret", { scope() == null }) { service.mapFromCaret() },
        )
    }
    val base = Dropdown({ "Base: ${service.base ?: "…"}" }, { branch() != null }) {
        val include = branch()?.includeUncommitted ?: true
        listOf(Check("Include Uncommitted Work", { branch()?.includeUncommitted ?: true }) { service.mapChanges(Scope.Branch(service.base, it)) }) +
            service.branches.map { name -> Pick(name, { name == service.base }) { service.mapChanges(Scope.Branch(name, include)) } }
    }
    val show = Dropdown({ "Show" }) {
        listOf(
            Check("Constructors", { service.options.toggles.constructors }) { on -> toggles { copy(constructors = on) } },
            Check("Fields", { service.options.toggles.fields }) { on -> toggles { copy(fields = on) } },
            Check("Getters and Setters", { service.options.toggles.accessors }) { on -> toggles { copy(accessors = on) } },
            Check("Tests", { service.options.tests }) { on -> service.change { it.copy(tests = on) } },
            Check("Unchanged Callers", { service.options.unchangedCallers }) { on -> service.change { it.copy(unchangedCallers = on) } },
        )
    }
    val groups = listOf("Package" to GroupBy.PACKAGE, "Layer" to GroupBy.LAYER, "Module" to GroupBy.MODULE, "None" to GroupBy.NONE)
    val group = Dropdown({ "Group by: ${groups.first { it.second == service.groupBy }.first}" }) {
        groups.map { (name, by) -> Pick(name, { service.groupBy == by }) { service.groupBy = by } }
    }
    // Short, so that the button after it stays in sight in a narrow panel.
    val flow = Dropdown({ service.model?.flows?.firstOrNull { it.id == service.options.flow }?.label?.let { StringUtil.shortenTextWithEllipsis(it, 20, 0) } ?: "All flows" },
        { service.model.let { it != null && (!it.flowsSearched || it.flows.isNotEmpty()) } }, FLOW_HINT) { flowItems(service) }
    val explain = object : DumbAwareAction() {
        init {
            templatePresentation.putClientProperty(ActionUtil.SHOW_TEXT_IN_TOOLBAR, true)
        }

        override fun getActionUpdateThread() = ActionUpdateThread.EDT
        override fun update(event: AnActionEvent) {
            val left = service.unexplained
            event.presentation.icon = if (service.explainingNow) AllIcons.Actions.Suspend else AllIcons.Actions.IntentionBulb
            event.presentation.text = if (service.explainingNow) "Stop the AI Tool" else "Explain with AI"
            event.presentation.isEnabled = service.explainingNow || !left.isEmpty
            event.presentation.description = when {
                service.explainingNow -> "Waiting for the AI tool"
                service.model == null -> "There is no map to explain"
                left.isEmpty -> "Everything in this view that can be explained is explained" + if (left.leftOut > 0) ". ${left.leftOut} left out." else ""
                else -> "Explains this view: $left"
            }
        }

        override fun actionPerformed(event: AnActionEvent) = if (service.explainingNow) service.stopExplaining() else service.explainView()
    }
    // The line below the map counts too, because in a narrow panel this is behind the arrow.
    val review = Dropdown({ service.progress.short }, { service.progress.total > 0 }, "What is left to review") {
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
    val refresh = object : DumbAwareAction() {
        override fun getActionUpdateThread() = ActionUpdateThread.EDT
        override fun update(event: AnActionEvent) {
            event.presentation.icon = if (service.busy) AllIcons.Actions.Suspend else AllIcons.Actions.Refresh
            event.presentation.text = if (service.busy) "Stop" else "Refresh"
        }

        override fun actionPerformed(event: AnActionEvent) = if (service.busy) service.cancel() else service.refresh()
    }
    val expand = object : DumbAwareAction() {
        override fun getActionUpdateThread() = ActionUpdateThread.EDT
        override fun update(event: AnActionEvent) {
            event.presentation.icon = if (service.expanded) AllIcons.General.CollapseComponent else AllIcons.General.ExpandComponent
            event.presentation.text = if (service.expanded) "Shrink" else "Expand"
        }

        override fun actionPerformed(event: AnActionEvent) = service.toggleExpanded()
    }
    return DefaultActionGroup(
        from, base, flow, explain, review, Do("Back", AllIcons.Actions.Back, { service.canGoBack }) { service.back() }, refresh,
    ).apply {
        addSeparator()
        addAll(show, group)
        addSeparator()
        addAll(
            Do("Zoom Out", AllIcons.General.ZoomOut) { zoom(Zoom.OUT) }, Do("Zoom In", AllIcons.General.ZoomIn) { zoom(Zoom.IN) },
            Do("Fit", AllIcons.General.FitContent) { zoom(Zoom.FIT) }, expand,
        )
    }
}

/** The menu of a method or a class on the map. */
internal fun showMapMenu(service: CodeMapService, id: String, at: RelativePoint) {
    val member = service.member(id)
    val classId = member?.classId ?: id.takeIf(service::isClass) ?: return
    val group = DefaultActionGroup()
    val gone = member?.status == Status.DELETED
    if (!gone) group.add(Do("Open Code") { service.open(id, focus = true) })
    group.add(Do("Show Before and After", enabled = { service.hasDifference(id) }) { service.showDifference(id) })
    service.reviewed(id)?.let { done -> group.add(Do(if (done) "Mark as Not Reviewed" else "Mark as Reviewed") { service.toggleReviewed(id) }) }
    if (member != null && !gone) {
        val callable = member.kind == MemberKind.METHOD || member.kind == MemberKind.CONSTRUCTOR
        group.addSeparator()
        if (member.kind != MemberKind.FIELD) group.add(Do("Start from Here") { service.startFrom(id) })
        group.add(Do("Add Its Callers", enabled = { !member.callersShown && member.callerCount != 0 }) {
            if ((member.callerCount ?: 0) > MAX_SHOWN_CALLERS) service.listCallers(id, at) else service.showCallers(id)
        })
        if (callable) group.add(Do("Add What It Calls", enabled = { !member.calleesShown }) { service.showCallees(id) })
        if (member.implementationCount > 1) {
            group.add(Do("Add Its ${member.implementationCount} Implementations", enabled = { !member.implementationsShown }) { service.showImplementations(id) })
        }
    }
    group.addSeparator("Show in this class")
    fun toggles() = service.options.togglesOf(classId)
    group.add(Check("Constructors", { toggles().constructors }) { service.setClassToggles(classId, toggles().copy(constructors = it)) })
    group.add(Check("Fields", { toggles().fields }) { service.setClassToggles(classId, toggles().copy(fields = it)) })
    group.add(Check("Getters and Setters", { toggles().accessors }) { service.setClassToggles(classId, toggles().copy(accessors = it)) })
    group.add(Do("Same as the Rest of the Map", enabled = { classId in service.options.classToggles }) { service.setClassToggles(classId, null) })

    JBPopupFactory.getInstance().createActionGroupPopup(
        null, group, DataManager.getInstance().getDataContext(at.component), JBPopupFactory.ActionSelectionAid.SPEEDSEARCH, false,
    ).show(at)
}
