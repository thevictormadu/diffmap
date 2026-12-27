package dev.codemap.ui

import com.intellij.ui.ColoredTreeCellRenderer
import com.intellij.ui.SimpleTextAttributes
import com.intellij.ui.components.JBLabel
import com.intellij.ui.components.JBScrollPane
import com.intellij.ui.treeStructure.Tree
import com.intellij.util.ui.JBUI
import com.intellij.util.ui.tree.TreeUtil
import dev.codemap.model.Certainty
import dev.codemap.model.ClassKind
import dev.codemap.model.MapClass
import dev.codemap.model.MapMember
import dev.codemap.model.MapModel
import dev.codemap.model.Status
import java.awt.BorderLayout
import javax.swing.JComponent
import javax.swing.JPanel
import javax.swing.JTree
import javax.swing.tree.DefaultMutableTreeNode
import javax.swing.tree.DefaultTreeModel

/** Shown when the IDE has no web browser: file, class, method, then the methods it calls. */
class TreeMapView(private val onSelect: (memberId: String) -> Unit) : MapView {
    private val treeModel = DefaultTreeModel(DefaultMutableTreeNode())
    internal val tree = Tree(treeModel)

    override val component: JComponent = JPanel(BorderLayout()).apply {
        add(
            JBLabel("This IDE has no built-in web browser, so the map is shown as a tree.").apply { border = JBUI.Borders.empty(8) },
            BorderLayout.NORTH,
        )
        add(JBScrollPane(tree), BorderLayout.CENTER)
    }

    init {
        tree.isRootVisible = false
        tree.showsRootHandles = true
        tree.cellRenderer = EntryRenderer()
        tree.addTreeSelectionListener { event ->
            val entry = (event.newLeadSelectionPath?.lastPathComponent as? DefaultMutableTreeNode)?.userObject as? Entry
            entry?.memberId?.let(onSelect)
        }
    }

    override fun show(model: MapModel) {
        treeModel.setRoot(buildTree(model))
        TreeUtil.expandAll(tree)
    }

    override fun dispose() = Unit

    /** [memberId] is set on methods and calls, so both can be selected. */
    data class Entry(val text: String, val detail: String, val memberId: String? = null)

    private class EntryRenderer : ColoredTreeCellRenderer() {
        override fun customizeCellRenderer(
            tree: JTree, value: Any?, selected: Boolean, expanded: Boolean, leaf: Boolean, row: Int, hasFocus: Boolean,
        ) {
            val entry = (value as? DefaultMutableTreeNode)?.userObject as? Entry ?: return
            append(entry.text)
            if (entry.detail.isNotEmpty()) append("  ${entry.detail}", SimpleTextAttributes.GRAYED_ATTRIBUTES)
        }
    }
}

internal fun buildTree(model: MapModel): DefaultMutableTreeNode {
    val members = model.members.associateBy { it.id }
    val classes = model.classes.associateBy { it.id }

    fun methodNode(member: MapMember) = node(member.label(), member.detail(), member.id).apply {
        model.edges.filter { it.from == member.id }.sortedBy { it.order }.forEach { edge ->
            val target = members.getValue(edge.to)
            val possible = if (edge.certainty == Certainty.POSSIBLE) "possible" else ""
            add(node("calls ${classes.getValue(target.classId).name}.${target.label()}", possible, target.id))
        }
    }

    fun classNode(cls: MapClass): DefaultMutableTreeNode =
        node(cls.name, if (cls.kind == ClassKind.CLASS) "" else cls.kind.name.lowercase()).apply {
            model.members.filter { it.classId == cls.id }.forEach { add(methodNode(it)) }
            model.classes.filter { it.parentClassId == cls.id }.forEach { add(classNode(it)) }
        }

    return DefaultMutableTreeNode().apply {
        model.files.forEach { file ->
            add(node(file.name, file.status.word()).apply {
                model.classes.filter { it.fileId == file.id && it.parentClassId == null }.forEach { add(classNode(it)) }
            })
        }
    }
}

private fun node(text: String, detail: String, memberId: String? = null) =
    DefaultMutableTreeNode(TreeMapView.Entry(text, detail, memberId))

private fun MapMember.label() = if ('(' in signature) signature.substringBefore('(') + "()" else signature

private fun MapMember.detail() = (listOf(status.word()) + attention?.reasons.orEmpty()).filter { it.isNotEmpty() }.joinToString(", ")

private fun Status.word() = if (this == Status.EXISTING) "" else name.lowercase()
