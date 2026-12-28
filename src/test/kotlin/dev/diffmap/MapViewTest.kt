package dev.diffmap

import com.intellij.openapi.util.Disposer
import com.intellij.testFramework.fixtures.BasePlatformTestCase
import com.intellij.ui.awt.RelativePoint
import dev.diffmap.model.Status
import dev.diffmap.ui.MapEvents
import dev.diffmap.view.PictureWalk
import dev.diffmap.view.GroupBy
import dev.diffmap.view.Grouping
import dev.diffmap.view.Picture
import dev.diffmap.view.PictureExplanation
import dev.diffmap.view.PictureMember
import dev.diffmap.view.ViewOptions
import dev.diffmap.view.project
import java.awt.Point
import dev.diffmap.ui.FromPage
import dev.diffmap.ui.MapTheme
import dev.diffmap.ui.Offer
import dev.diffmap.ui.ToPage
import dev.diffmap.ui.TreeMapView
import dev.diffmap.ui.buildTree
import dev.diffmap.ui.createMapView
import dev.diffmap.ui.loadPage
import javax.swing.tree.DefaultMutableTreeNode

class MapViewTest : BasePlatformTestCase() {
    fun `test tree is shown when the browser is unavailable`() {
        val view = createMapView(testRootDisposable, Recorder(), browserAvailable = false)
        assertFalse("So it never says that arrows are shown as counts", view.drawsArrows)
        assertInstanceOf(view, TreeMapView::class.java)
    }

    fun `test a row of deleted methods opens and closes in the tree`() {
        val toggled = mutableListOf<String>()
        val view = TreeMapView(object : MapEvents by Recorder() {
            override fun toggle(id: String) { toggled += id }
        })
        val picture = picture()
        val row = PictureMember("deleted:x", picture.classes.first().id, "2 deleted methods", "2 deleted methods", Status.DELETED, emptyList(), false, false, folded = true)
        for (folded in listOf(true, false)) {
            view.show(picture.copy(members = picture.members + row.copy(folded = folded)), fresh = true)
            view.select(row.id)
            view.activate(Point(0, 0))
        }
        assertEquals(listOf(row.id, row.id), toggled)
    }

    fun `test the tree says the name of a file and its only class once`() {
        val picture = picture()
        val cls = picture.classes.first { it.mark == "interface" }
        val entries = buildTree(picture.copy(files = picture.files.map { if (it.id == cls.fileId) it.copy(only = cls.id, label = "repository") else it }))
            .depthFirstEnumeration().toList().mapNotNull { (it as DefaultMutableTreeNode).userObject as? TreeMapView.Entry }
        val one = entries.single { "OrderRepository.java" in it.text || it.id == cls.id && !it.text.startsWith("calls") }
        assertEquals("interface OrderRepository.java", one.text)
        assertEquals("repository", one.detail)
        assertEquals("It opens the class and has its menu", cls.id to true, one.id to one.hasMenu)
        assertEquals("What selects the file finds it too", cls.fileId, one.fileId)
        assertTrue("Its methods are right below", entries.any { it.text == "save()" })
    }

    fun `test tree lists file, class, method and calls`() {
        val lines = mutableListOf<String>()
        fun walk(node: DefaultMutableTreeNode, depth: Int) {
            (node.userObject as? TreeMapView.Entry)?.let { lines += "  ".repeat(depth) + "${it.text} ${it.detail}".trim() }
            node.children().asSequence().forEach { walk(it as DefaultMutableTreeNode, depth + 1) }
        }
        walk(buildTree(picture()), -1)
        assertEquals(
            """
            OrderController.java new
              OrderController
                createOrder() new
                  calls OrderService.placeOrder()
            OrderService.java new
              OrderService
                placeOrder() new
                  calls OrderService.validate()
                  calls PriceCalculator.total()
                  calls interface OrderRepository.save()
                  calls EmailSender.sendReceipt()
                validate() new
              PriceCalculator
                total() new
            OrderRepository.java
              interface OrderRepository
                save() Writes to database
            EmailSender.java new
              EmailSender
                sendReceipt() new
            """.trimIndent(),
            lines.joinToString("\n"),
        )
    }

    fun `test the tree explains a method on hover`() {
        val picture = picture()
        val said = picture.copy(members = picture.members.map { it.copy(tooltip = "placeOrder()", explanation = PictureExplanation("AI explanation", "a < b", null, "Fake")) })
        val view = TreeMapView(Recorder())
        Disposer.register(testRootDisposable, view)
        view.show(said, fresh = true)
        view.select("shop.OrderService#placeOrder(OrderRequest)")
        val row = view.tree.selectionRows!!.single()
        val shown = view.tree.cellRenderer.getTreeCellRendererComponent(view.tree, view.tree.getPathForRow(row).lastPathComponent, false, false, false, row, false)
        assertEquals("<html>AI explanation (Fake): a &lt; b<br>placeOrder()", (shown as javax.swing.JComponent).toolTipText)
    }

    fun `test a walk is shown in the tree`() {
        val picture = picture()
        val edge = picture.edges.first { e -> picture.members.any { it.id == e.from } && picture.members.any { it.id == e.to } }
        val view = TreeMapView(Recorder())
        Disposer.register(testRootDisposable, view)
        view.show(picture.copy(walk = PictureWalk(listOf(edge.from, edge.to), listOf(edge.id))), fresh = true)
        for (id in listOf(edge.from, edge.to)) {
            view.select(id)
            val entry = (view.tree.selectionPath!!.lastPathComponent as DefaultMutableTreeNode).userObject as TreeMapView.Entry
            assertFalse("the method itself, not a call of it: ${entry.text}", entry.text.startsWith("calls "))
            assertTrue(entry.detail, entry.onWay && entry.detail.startsWith("on the way"))
        }
        val marked = (view.tree.model.root as DefaultMutableTreeNode).depthFirstEnumeration().toList()
            .mapNotNull { (it as DefaultMutableTreeNode).userObject as? TreeMapView.Entry }.filter { it.onWay }
        assertEquals("both methods and the call between them", 3, marked.size)
    }

    fun `test a click in the tree selects a method and a double-click opens it`() {
        val events = Recorder()
        val view = TreeMapView(events)
        Disposer.register(testRootDisposable, view)
        view.show(picture(), fresh = true)
        view.select("shop.OrderService#placeOrder(OrderRequest)")
        assertFalse("one click only selects", view.activate(Point()))
        assertEquals(emptyList<String>(), events.opened)
        view.openSelected(focus = true)
        assertEquals(listOf("shop.OrderService#placeOrder(OrderRequest)"), events.opened)
    }

    fun `test the tree has a menu for a method and one for the map`() {
        val events = Recorder()
        val view = TreeMapView(events)
        Disposer.register(testRootDisposable, view)
        view.show(picture(), fresh = true)
        view.select("shop.OrderService#placeOrder(OrderRequest)")
        view.openMenu(Point())
        view.tree.clearSelection()
        view.openMenu(Point())
        assertEquals(listOf("shop.OrderService#placeOrder(OrderRequest)", null), events.menus)
    }

    fun `test messages use the shape the page expects`() {
        assertEquals(FromPage.Open("m1", false), FromPage.parse("""{"type":"open","id":"m1","focus":false}"""))
        assertEquals(FromPage.Tick("m1"), FromPage.parse("""{"type":"tick","id":"m1"}"""))
        assertEquals(FromPage.Ready, FromPage.parse("""{"type":"ready"}"""))
        assertEquals(FromPage.More("m1", "callees", 3.0, 4.0), FromPage.parse("""{"type":"more","id":"m1","direction":"callees","x":3,"y":4}"""))
        assertEquals(FromPage.HiddenChanges("c1"), FromPage.parse("""{"type":"hiddenChanges","id":"c1"}"""))
        assertEquals(FromPage.Hidden("m1", "callers"), FromPage.parse("""{"type":"hidden","id":"m1","direction":"callers"}"""))
        assertEquals(FromPage.Used, FromPage.parse("""{"type":"used"}"""))
        assertEquals(FromPage.ShowHand("open"), FromPage.parse("""{"type":"hand","hand":"open"}"""))
        assertEquals(FromPage.ShowHand(null), FromPage.parse("""{"type":"hand","hand":null}"""))
        assertEquals(FromPage.Explain, FromPage.parse("""{"type":"explain"}"""))
        assertEquals(FromPage.MapMenu(3.0, 4.0), FromPage.parse("""{"type":"mapMenu","x":3,"y":4}"""))
        assertEquals("""{"type":"offer","offer":{"text":"Explain 1 method in view","ids":["m1"]}}""", ToPage.ShowOffer(Offer("Explain 1 method in view", setOf("m1"))).toJson())
        assertEquals("""{"type":"offer","offer":null}""", ToPage.ShowOffer(null).toJson())
        assertEquals("""{"type":"select","id":"m1"}""", ToPage.Select("m1").toJson())
        val theme = ToPage.ThemeChanged(MapTheme.current()).toJson()
        assertTrue(theme, theme.startsWith("""{"type":"theme","theme":{"dark":"""))
        assertTrue(theme, Regex(""""background":"#[0-9a-f]{6}"""").containsMatchIn(theme))
    }

    fun `test page is self-contained and blocks the network`() {
        val page = loadPage()
        assertTrue(page.contains("default-src 'none'"))
        assertFalse(Regex("""<(script|link|img|iframe)[^>]*\b(src|href)=""").containsMatchIn(page))
    }

    /** The order service from the plan, as the map model that analysis would produce. */
    private fun picture(): Picture {
        val model = testMap("order-service")
        return project(Grouping.of(model, GroupBy.NONE).apply(model), ViewOptions()).picture
    }

    private class Recorder : MapEvents {
        val opened = mutableListOf<String>()
        override fun open(id: String, focus: Boolean) { opened += id }
        override fun toggle(id: String) = Unit
        override fun showCallers(id: String, at: RelativePoint) = Unit
        override fun showCallees(id: String, at: RelativePoint) = Unit
        override fun toggleHidden(id: String, callers: Boolean) = Unit
        override fun showHiddenChanges(classId: String) = Unit
        override fun showImplementations(id: String) = Unit
        override fun listUnresolved(id: String, at: RelativePoint) = Unit
        override fun listCallers(id: String, at: RelativePoint) = Unit
        override fun openArrow(id: String, at: RelativePoint) = Unit
        val menus = mutableListOf<String?>()
        override fun openMenu(id: String, at: RelativePoint) { menus += id }
        override fun openMapMenu(at: RelativePoint) { menus += null }
        override fun explainView() = Unit
        override fun toggleReviewed(id: String) = Unit
        override fun walkFrom(id: String) = Unit
        override fun pressWalk(name: String, value: String?) = Unit
        override fun used() = Unit
    }
}
