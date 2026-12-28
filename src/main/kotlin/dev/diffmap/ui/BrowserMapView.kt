package dev.diffmap.ui

import com.intellij.ide.ui.LafManagerListener
import com.intellij.openapi.application.ApplicationManager
import com.intellij.openapi.diagnostic.logger
import com.intellij.openapi.util.Disposer
import com.intellij.ui.awt.RelativePoint
import com.intellij.ui.components.Magnificator
import com.intellij.ui.components.ZoomableViewport
import com.intellij.ui.jcef.JBCefBrowser
import com.intellij.ui.jcef.JBCefBrowserBase
import com.intellij.ui.jcef.JBCefJSQuery
import dev.diffmap.explain.providers.PROVIDERS
import dev.diffmap.view.Picture
import org.cef.browser.CefBrowser
import org.cef.browser.CefFrame
import org.cef.handler.CefDisplayHandlerAdapter
import org.cef.handler.CefLoadHandlerAdapter
import java.awt.BorderLayout
import java.awt.Cursor
import java.awt.Point
import javax.swing.JComponent
import javax.swing.JPanel

private const val PAGE_URL = "https://diffmap.invalid/map.html"
private val LOG = logger<BrowserMapView>()

/** Shows the bundled page. The page is one self-contained document and cannot reach the network. */
class BrowserMapView(private val events: MapEvents) : MapView {
    private val browser = JBCefBrowser.createBuilder().build()
    private val fromPage = JBCefJSQuery.create(browser as JBCefBrowserBase)

    // These are only touched on the interface thread.
    private var ready = false
    private var picture: Picture? = null
    private var selection: String? = null
    private var offer: Offer? = null
    private var walk: WalkCard? = null

    @Volatile
    private var disposed = false

    /** The hand that is shown, and what the browser would show without it. */
    private var hand: Hand? = null
    private var usual = Cursor.DEFAULT_CURSOR

    override val drawsArrows = true
    override val component: JComponent = PinchPanel { by, at -> if (ready) send(ToPage.Zoom(by, at.x, at.y)) }

    // The browser's own component does nothing with a pinch.
    private class PinchPanel(private val zoom: (by: Double, at: Point) -> Unit) : JPanel(BorderLayout()), ZoomableViewport {
        private var at = Point()
        private var scale = 1.0

        override fun requestFocusInWindow() = components.firstOrNull()?.requestFocusInWindow() ?: false

        /** The IDE only looks whether there is one. */
        override fun getMagnificator() = Magnificator { _, point -> point }

        override fun magnificationStarted(at: Point) {
            this.at = at
            scale = 1.0
        }

        /** [magnification] is counted from the start of the pinch: 1 is twice as large, and -1 half as large. */
        override fun magnify(magnification: Double) {
            val next = if (magnification < 0) 1 / (1 - magnification) else 1 + magnification
            zoom(next / scale, at)
            scale = next
        }

        override fun magnificationFinished(magnification: Double) = Unit
    }

    init {
        component.add(browser.component, BorderLayout.CENTER)
        Disposer.register(this, browser)
        Disposer.register(browser, fromPage)

        fromPage.addHandler { text ->
            ApplicationManager.getApplication().invokeLater({ receive(FromPage.parse(text)) }, { disposed })
            null
        }
        browser.jbCefClient.addLoadHandler(object : CefLoadHandlerAdapter() {
            override fun onLoadEnd(cefBrowser: CefBrowser, frame: CefFrame, httpStatusCode: Int) {
                if (frame.isMain) run("diffMap.connect((message) => { ${fromPage.inject("message")} });")
            }
        }, browser.cefBrowser)
        // A browser with a window of its own shows the page's cursors itself.
        if (browser.isOffScreenRendering) browser.jbCefClient.addDisplayHandler(object : CefDisplayHandlerAdapter() {
            override fun onCursorChange(cefBrowser: CefBrowser, cursor: Int): Boolean {
                ApplicationManager.getApplication().invokeLater({
                    usual = cursor
                    showCursor()
                }, { disposed })
                return true
            }
        }, browser.cefBrowser)
        ApplicationManager.getApplication().messageBus.connect(this)
            .subscribe(LafManagerListener.TOPIC, LafManagerListener { if (ready) sendTheme() })

        browser.loadHTML(loadPage(), PAGE_URL)
    }

    override fun show(picture: Picture, fresh: Boolean) {
        this.picture = picture
        if (fresh) selection = null
        if (ready) send(ToPage.ShowPicture(picture, fresh))
    }

    override fun offer(offer: Offer?) {
        if (offer == this.offer) return
        this.offer = offer
        if (ready) send(ToPage.ShowOffer(offer))
    }

    override fun walk(card: WalkCard?): Boolean {
        if (card != walk) {
            walk = card
            if (ready) send(ToPage.ShowWalk(card))
        }
        return true
    }

    override fun select(id: String) {
        selection = id
        if (ready) send(ToPage.Select(id))
    }

    private fun receive(message: FromPage) {
        when (message) {
            is FromPage.Ready -> {
                ready = true
                sendTheme()
                send(ToPage.ShowLogos(PROVIDERS.mapNotNull { tool -> tool.logo?.let { tool.name to it } }.toMap()))
                picture?.let { send(ToPage.ShowPicture(it, fresh = true)) }
                selection?.let { send(ToPage.Select(it)) }
                offer?.let { send(ToPage.ShowOffer(it)) }
                walk?.let { send(ToPage.ShowWalk(it)) }
            }
            is FromPage.Open -> events.open(message.id, message.focus)
            is FromPage.Toggle -> events.toggle(message.id)
            is FromPage.More -> if (message.direction == "callers") events.showCallers(message.id, at(message.x, message.y)) else events.showCallees(message.id, at(message.x, message.y))
            is FromPage.Hidden -> events.toggleHidden(message.id, message.direction == "callers")
            is FromPage.HiddenChanges -> events.showHiddenChanges(message.id)
            is FromPage.Action -> when (message.action) {
                "implementations" -> events.showImplementations(message.id)
                "unresolved" -> events.listUnresolved(message.id, at(message.x, message.y))
            }
            is FromPage.Menu -> events.openMenu(message.id, at(message.x, message.y))
            is FromPage.MapMenu -> events.openMapMenu(at(message.x, message.y))
            is FromPage.Walk -> events.walkFrom(message.id)
            is FromPage.Press -> events.pressWalk(message.name, message.value)
            is FromPage.Explain -> events.explainView()
            is FromPage.Callers -> events.listCallers(message.id, at(message.x, message.y))
            is FromPage.Arrow -> events.openArrow(message.id, at(message.x, message.y))
            is FromPage.ShowHand -> show(message.hand?.let { if (it == "closed") Hand.CLOSED else Hand.OPEN })
            is FromPage.Used -> events.used()
            is FromPage.Tick -> events.toggleReviewed(message.id)
            is FromPage.Rendered ->
                LOG.info("Map drawn: ${message.methods} methods, ${message.arrows} arrows, ${message.millis} ms, scale ${message.scale}")
            is FromPage.Failed -> LOG.warn("Map could not be drawn: ${message.message}")
        }
    }

    private fun show(next: Hand?) {
        hand = next
        if (browser.isOffScreenRendering) showCursor()
    }

    private fun showCursor() {
        browser.cefBrowser.uiComponent.cursor = hand?.cursor ?: Cursor.getPredefinedCursor(usual)
    }

    private fun at(x: Double, y: Double) = RelativePoint(component, Point(x.toInt(), y.toInt()))

    private fun sendTheme() = send(ToPage.ThemeChanged(MapTheme.current()))

    private fun send(message: ToPage) = run("diffMap.receive(${message.toJson()});")

    private fun run(script: String) = browser.cefBrowser.executeJavaScript(script, PAGE_URL, 0)

    override fun dispose() {
        disposed = true
    }
}

internal fun loadPage(): String {
    val stream = checkNotNull(BrowserMapView::class.java.getResourceAsStream("/diffmap/map.html")) { "The map page is missing from the plugin" }
    return stream.use { it.readBytes().decodeToString() }
}
