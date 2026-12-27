package dev.codemap

import com.intellij.openapi.util.Disposer
import com.intellij.testFramework.fixtures.BasePlatformTestCase
import com.intellij.util.ui.tree.TreeUtil
import dev.codemap.model.Sample
import dev.codemap.ui.FromPage
import dev.codemap.ui.MapTheme
import dev.codemap.ui.ToPage
import dev.codemap.ui.TreeMapView
import dev.codemap.ui.buildTree
import dev.codemap.ui.createMapView
import dev.codemap.ui.loadPage
import javax.swing.tree.DefaultMutableTreeNode

class MapViewTest : BasePlatformTestCase() {
    fun `test tree is shown when the browser is unavailable`() {
        val view = createMapView(testRootDisposable, onSelect = {}, browserAvailable = false)
        assertInstanceOf(view, TreeMapView::class.java)
    }

    fun `test tree lists file, class, method and calls`() {
        val lines = mutableListOf<String>()
        fun walk(node: DefaultMutableTreeNode, depth: Int) {
            (node.userObject as? TreeMapView.Entry)?.let { lines += "  ".repeat(depth) + "${it.text} ${it.detail}".trim() }
            node.children().asSequence().forEach { walk(it as DefaultMutableTreeNode, depth + 1) }
        }
        walk(buildTree(Sample.ORDER_SERVICE.load()), -1)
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
                  calls OrderRepository.save()
                  calls EmailSender.sendReceipt()
                validate() new
              PriceCalculator
                total() new
            OrderRepository.java
              OrderRepository interface
                save() Writes to database
            EmailSender.java new
              EmailSender
                sendReceipt() new
            """.trimIndent(),
            lines.joinToString("\n"),
        )
    }

    fun `test selecting a method in the tree reports its id`() {
        val selected = mutableListOf<String>()
        val view = TreeMapView { selected += it }
        Disposer.register(testRootDisposable, view)
        view.show(Sample.ORDER_SERVICE.load())
        val node = TreeUtil.treeNodeTraverser(view.tree.model.root as DefaultMutableTreeNode)
            .filterIsInstance<DefaultMutableTreeNode>()
            .first { (it.userObject as? TreeMapView.Entry)?.text == "placeOrder()" }
        view.tree.selectionPath = TreeUtil.getPathFromRoot(node)
        assertEquals(listOf("shop.OrderService#placeOrder(OrderRequest)"), selected)
    }

    fun `test messages use the shape the page expects`() {
        assertEquals(FromPage.Select("m1"), FromPage.parse("""{"type":"select","id":"m1"}"""))
        assertEquals(FromPage.Ready, FromPage.parse("""{"type":"ready"}"""))
        assertEquals("""{"type":"selected","id":"m1"}""", ToPage.Selected("m1").toJson())
        val theme = ToPage.ThemeChanged(MapTheme.current()).toJson()
        assertTrue(theme, theme.startsWith("""{"type":"theme","theme":{"dark":"""))
        assertTrue(theme, Regex(""""background":"#[0-9a-f]{6}"""").containsMatchIn(theme))
    }

    fun `test page is self-contained and blocks the network`() {
        val page = loadPage()
        assertTrue(page.contains("default-src 'none'"))
        assertFalse(Regex("""<(script|link|img|iframe)[^>]*\b(src|href)=""").containsMatchIn(page))
    }
}
