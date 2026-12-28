package dev.diffmap.ui

import com.intellij.openapi.util.text.StringUtil
import com.intellij.ui.ColoredTreeCellRenderer
import com.intellij.ui.PopupHandler
import com.intellij.ui.SimpleTextAttributes
import com.intellij.ui.awt.RelativePoint
import com.intellij.ui.components.JBLabel
import com.intellij.ui.components.JBScrollPane
import com.intellij.ui.treeStructure.Tree
import com.intellij.util.ui.JBUI
import com.intellij.util.ui.tree.TreeUtil
import dev.diffmap.model.Certainty
import dev.diffmap.view.Picture
import dev.diffmap.view.PictureClass
import dev.diffmap.view.PictureFile
import dev.diffmap.view.PictureMember
import java.awt.BorderLayout
import java.awt.Component
import java.awt.Point
import java.awt.event.KeyAdapter
import java.awt.event.KeyEvent
import java.awt.event.MouseAdapter
import java.awt.event.MouseEvent
import javax.swing.JComponent
import javax.swing.JPanel
import javax.swing.JTree
import javax.swing.ToolTipManager
import javax.swing.tree.DefaultMutableTreeNode
import javax.swing.tree.DefaultTreeModel

/** Shown when the IDE has no web browser: file, class, method, then the methods it calls. */
class TreeMapView(private val events: MapEvents) : MapView {
    private val treeModel = DefaultTreeModel(DefaultMutableTreeNode())
    internal val tree = Tree(treeModel)

    override val drawsArrows = false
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
        tree.toggleClickCount = 0 // A double-click opens code. The arrows open and close.
        ToolTipManager.sharedInstance().registerComponent(tree)
        tree.addMouseListener(object : MouseAdapter() {
            override fun mousePressed(event: MouseEvent) = events.used()
            override fun mouseClicked(event: MouseEvent) {
                if (event.button != MouseEvent.BUTTON1 || tree.getPathForLocation(event.x, event.y) == null) return
                if (event.clickCount == 2) openSelected(focus = false) else if (event.clickCount == 1) activate(event.point)
            }
        })
        tree.addMouseListener(object : PopupHandler() {
            override fun invokePopup(component: Component, x: Int, y: Int) {
                val path = tree.getPathForLocation(x, y)
                if (path == null) tree.clearSelection() else TreeUtil.selectPath(tree, path)
                openMenu(Point(x, y))
            }
        })
        tree.addKeyListener(object : KeyAdapter() {
            override fun keyPressed(event: KeyEvent) {
                events.used()
                val menu = event.keyCode == KeyEvent.VK_CONTEXT_MENU || event.keyCode == KeyEvent.VK_F10 && event.isShiftDown
                if (event.keyCode != KeyEvent.VK_ENTER && !menu) return
                event.consume()
                if (menu) return openMenu(tree.selectionPath?.let(tree::getPathBounds)?.let { Point(it.x, it.y + it.height) } ?: Point())
                if (!activate(tree.getPathBounds(tree.selectionPath ?: return)!!.location)) openSelected(focus = true)
            }
        })
    }

    private fun selected() = (tree.selectionPath?.lastPathComponent as? DefaultMutableTreeNode)?.userObject as? Entry

    /** The menu of the selected method or class, or of the map. */
    internal fun openMenu(at: Point) {
        val entry = selected()?.takeIf { it.hasMenu }
        if (entry == null) events.openMapMenu(RelativePoint(tree, at)) else events.openMenu(entry.id, RelativePoint(tree, at))
    }

    /** The menus offer it here. */
    override fun walk(card: WalkCard?) = false

    override fun offer(offer: Offer?) = Unit

    /** What a click does. Returns false when it only selects. */
    internal fun activate(at: Point): Boolean {
        val entry = selected() ?: return false
        when {
            entry.callersOf != null -> events.listCallers(entry.callersOf, RelativePoint(tree, at))
            entry.collapsed -> events.toggle(entry.id)
            else -> return false
        }
        return true
    }

    /** What a double-click does, or Enter where a click only selects. */
    internal fun openSelected(focus: Boolean) {
        selected()?.takeIf { it.callersOf == null && !it.collapsed }?.let { events.open(it.id, focus) }
    }

    override fun show(picture: Picture, fresh: Boolean) {
        val before = selected()?.id
        treeModel.setRoot(buildTree(picture))
        TreeUtil.expandAll(tree)
        if (!fresh && before != null) select(before)
    }

    override fun select(id: String) {
        val node = TreeUtil.treeNodeTraverser(treeModel.root as DefaultMutableTreeNode).filterIsInstance<DefaultMutableTreeNode>()
            .filter { node -> (node.userObject as? Entry)?.let { it.id == id || it.fileId == id } == true }
            .minByOrNull { node -> (node.userObject as Entry).call } ?: return
        TreeUtil.selectPath(tree, TreeUtil.getPathFromRoot(node))
    }

    override fun dispose() = Unit

    data class Entry(
        val text: String, val detail: String, val id: String,
        /** With [collapsed], a click opens or closes it. */
        val tooltip: String? = null, val hasMenu: Boolean = false, val collapsed: Boolean = false, val callersOf: String? = null,
        /** The file that this class is drawn as one with. */
        val fileId: String? = null,
        /** On the way of a walk. */
        val onWay: Boolean = false,
        /** A line that only names what is called, which has a place of its own. */
        val call: Boolean = false,
    )

    private class EntryRenderer : ColoredTreeCellRenderer() {
        override fun customizeCellRenderer(
            tree: JTree, value: Any?, selected: Boolean, expanded: Boolean, leaf: Boolean, row: Int, hasFocus: Boolean,
        ) {
            val entry = (value as? DefaultMutableTreeNode)?.userObject as? Entry ?: return
            append(entry.text, if (entry.onWay) SimpleTextAttributes.REGULAR_BOLD_ATTRIBUTES else SimpleTextAttributes.REGULAR_ATTRIBUTES)
            toolTipText = entry.tooltip?.let { text -> "<html>" + text.lines().joinToString("<br>") { StringUtil.escapeXmlEntities(it) } }
            if (entry.detail.isNotEmpty()) append("  ${entry.detail}", SimpleTextAttributes.GRAYED_ATTRIBUTES)
        }
    }
}

private fun reviewText(reviewed: Boolean?) = listOfNotNull(when (reviewed) { true -> "reviewed"; false -> "not reviewed"; null -> null })

private fun hiddenText(member: PictureMember) = listOfNotNull(
    member.hiddenCallers?.takeIf { !it.shown }?.let { it.label + if (it.label.startsWith("1 ")) " caller" else " callers" },
    member.hiddenCallees?.takeIf { !it.shown }?.let { it.label + if (it.label.startsWith("1 ")) " call" else " calls" },
)

private fun PictureMember.hover() = listOfNotNull(explanation?.sentence(), tooltip, hiddenCallers?.text, hiddenCallees?.text).joinToString("\n")

internal fun buildTree(picture: Picture): DefaultMutableTreeNode {
    val members = picture.members.associateBy { it.id }
    val classes = picture.classes.associateBy { it.id }
    val way = picture.walk?.path.orEmpty().toSet()
    val walked = picture.walk?.edges.orEmpty().toSet()
    val names = picture.groups.associate { it.id to it.name } + picture.files.associate { it.id to it.name } + classes.mapValues { it.value.named() } +
        members.mapValues { "${classes.getValue(it.value.classId).named()}.${it.value.label}" }

    fun calls(id: String) = picture.edges.filter { it.from == id }.map { edge ->
        val detail = listOfNotNull("possible".takeIf { edge.certainty == Certainty.POSSIBLE }, "×${edge.count}".takeIf { edge.count > 1 })
        node(TreeMapView.Entry("calls ${names.getValue(edge.to)}", detail.joinToString(", "), edge.to, listOfNotNull(edge.explanation?.sentence(), members[edge.to]?.hover()).joinToString("\n").ifEmpty { null }, hasMenu = edge.to in members || edge.to in classes, onWay = edge.id in walked, call = true))
    }

    fun methodNode(member: PictureMember) =
        node(TreeMapView.Entry(member.label, (listOfNotNull("on the way".takeIf { member.id in way }) + member.tags.map { it.text } + hiddenText(member) + reviewText(member.reviewed)).joinToString(", "), member.id, member.hover(), hasMenu = true, collapsed = member.folded != null, onWay = member.id in way), calls(member.id))

    fun about(file: PictureFile) = listOfNotNull(file.status.name.lowercase().takeIf { it != "existing" }, file.label, file.more) + file.notes

    /** With [file], the class is drawn as one with it, under the name of the file. */
    fun classNode(cls: PictureClass, file: PictureFile? = null): DefaultMutableTreeNode = node(
        TreeMapView.Entry(
            if (file == null) cls.named() else listOfNotNull(cls.mark, file.name).joinToString(" "),
            (file?.let(::about).orEmpty() + cls.notes + cls.flags + reviewText(cls.reviewed)).joinToString(", "), cls.id, file?.tooltip, hasMenu = true, fileId = file?.id,
        ),
        calls(cls.id) + picture.members.filter { it.classId == cls.id }.map(::methodNode) +
            picture.classes.filter { it.parentClassId == cls.id }.map { classNode(it) },
    )

    fun fileNode(file: PictureFile) = classes[file.only]?.let { classNode(it, file) } ?: node(
        TreeMapView.Entry(
            file.name, about(file).joinToString(", "), file.id, file.tooltip.takeIf { file.more != null }, collapsed = file.collapsed, callersOf = file.callersOf,
        ),
        calls(file.id) + picture.classes.filter { it.fileId == file.id && it.parentClassId == null }.map { classNode(it) },
    )

    val groups = picture.groups.map { it.id }.toSet()
    return DefaultMutableTreeNode().apply {
        picture.files.filter { it.groupId !in groups }.forEach { add(fileNode(it)) }
        picture.groups.forEach { group ->
            add(node(
                TreeMapView.Entry(group.name, if (group.collapsed) group.summary else "", group.id, collapsed = group.collapsed),
                calls(group.id) + picture.files.filter { it.groupId == group.id }.map(::fileNode),
            ))
        }
    }
}

private fun node(entry: TreeMapView.Entry, children: List<DefaultMutableTreeNode> = emptyList()) =
    DefaultMutableTreeNode(entry).apply { children.forEach(::add) }
