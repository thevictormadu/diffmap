package dev.codemap.ui

import com.intellij.ide.ui.LafManagerListener
import com.intellij.openapi.application.ApplicationManager
import com.intellij.openapi.diagnostic.logger
import com.intellij.openapi.util.Disposer
import com.intellij.ui.jcef.JBCefBrowser
import com.intellij.ui.jcef.JBCefBrowserBase
import com.intellij.ui.jcef.JBCefJSQuery
import dev.codemap.model.MapModel
import org.cef.browser.CefBrowser
import org.cef.browser.CefFrame
import org.cef.handler.CefLoadHandlerAdapter
import javax.swing.JComponent

private const val PAGE_URL = "https://code-map.invalid/map.html"
private val LOG = logger<BrowserMapView>()

/** Shows the bundled page. The page is one self-contained document and cannot reach the network. */
class BrowserMapView(private val onSelect: (memberId: String) -> Unit) : MapView {
    private val browser = JBCefBrowser.createBuilder().build()
    private val fromPage = JBCefJSQuery.create(browser as JBCefBrowserBase)

    // Both are only touched on the interface thread.
    private var ready = false
    private var model: MapModel? = null

    @Volatile
    private var disposed = false

    override val component: JComponent get() = browser.component

    init {
        Disposer.register(this, browser)
        Disposer.register(browser, fromPage)

        fromPage.addHandler { text ->
            ApplicationManager.getApplication().invokeLater({ receive(FromPage.parse(text)) }, { disposed })
            null
        }
        browser.jbCefClient.addLoadHandler(object : CefLoadHandlerAdapter() {
            override fun onLoadEnd(cefBrowser: CefBrowser, frame: CefFrame, httpStatusCode: Int) {
                if (frame.isMain) run("codeMap.connect((message) => { ${fromPage.inject("message")} });")
            }
        }, browser.cefBrowser)
        ApplicationManager.getApplication().messageBus.connect(this)
            .subscribe(LafManagerListener.TOPIC, LafManagerListener { if (ready) sendTheme() })

        browser.loadHTML(loadPage(), PAGE_URL)
    }

    override fun show(model: MapModel) {
        this.model = model
        if (ready) send(ToPage.ShowModel(model))
    }

    private fun receive(message: FromPage) {
        when (message) {
            is FromPage.Ready -> {
                ready = true
                sendTheme()
                model?.let { send(ToPage.ShowModel(it)) }
            }
            is FromPage.Select -> {
                onSelect(message.id)
                send(ToPage.Selected(message.id))
            }
            is FromPage.Rendered ->
                LOG.info("Map drawn: ${message.methods} methods, ${message.arrows} arrows, ${message.millis} ms, scale ${message.scale}")
            is FromPage.Failed -> LOG.warn("Map could not be drawn: ${message.message}")
        }
    }

    private fun sendTheme() = send(ToPage.ThemeChanged(MapTheme.current()))

    private fun send(message: ToPage) = run("codeMap.receive(${message.toJson()});")

    private fun run(script: String) = browser.cefBrowser.executeJavaScript(script, PAGE_URL, 0)

    override fun dispose() {
        disposed = true
    }
}

internal fun loadPage(): String {
    val stream = checkNotNull(BrowserMapView::class.java.getResourceAsStream("/codemap/map.html")) { "The map page is missing from the plugin" }
    return stream.use { it.readBytes().decodeToString() }
}
