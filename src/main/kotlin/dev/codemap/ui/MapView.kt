package dev.codemap.ui

import com.intellij.openapi.Disposable
import com.intellij.openapi.util.Disposer
import com.intellij.ui.jcef.JBCefApp
import dev.codemap.model.MapModel
import javax.swing.JComponent

/** One way of showing a map: the web page, or a tree when the IDE has no web browser. */
interface MapView : Disposable {
    val component: JComponent
    fun show(model: MapModel)
}

fun createMapView(
    parent: Disposable,
    onSelect: (memberId: String) -> Unit,
    browserAvailable: Boolean = JBCefApp.isSupported(),
): MapView {
    val view = if (browserAvailable) BrowserMapView(onSelect) else TreeMapView(onSelect)
    Disposer.register(parent, view)
    return view
}
