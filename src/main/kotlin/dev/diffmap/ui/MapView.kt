package dev.diffmap.ui

import com.intellij.openapi.Disposable
import com.intellij.openapi.util.Disposer
import com.intellij.ui.awt.RelativePoint
import com.intellij.ui.jcef.JBCefApp
import dev.diffmap.view.Picture
import kotlinx.serialization.Serializable
import javax.swing.JComponent

/** One way of showing a map: the web page, or a tree when the IDE has no web browser. */
interface MapView : Disposable {
    val component: JComponent

    /** [fresh] starts a new map. Otherwise every file keeps its place. */
    fun show(picture: Picture, fresh: Boolean)
    fun select(id: String)

    /** Offers to explain the view at the methods in [offer], or nowhere. */
    fun offer(offer: Offer?)
}

/** [text] says what would be explained, and [ids] are the methods that have no explanation of their current code. */
@Serializable
data class Offer(val text: String, val ids: Set<String>)

/** What the developer did on the map. Ids are those of a [Picture]. */
interface MapEvents {
    fun open(id: String, focus: Boolean)
    fun toggle(id: String)
    fun showCallers(id: String, at: RelativePoint)
    fun showCallees(id: String, at: RelativePoint)

    /** Shows what the view hides next to one method, or hides it again. */
    fun toggleHidden(id: String, callers: Boolean)

    /** Shows the changed members of a class that the view hides. */
    fun showHiddenChanges(classId: String)
    fun showImplementations(id: String)
    fun listUnresolved(id: String, at: RelativePoint)
    fun listCallers(id: String, at: RelativePoint)
    fun openArrow(id: String, at: RelativePoint)
    fun openMenu(id: String, at: RelativePoint)

    /** The menu of the map itself, on an empty part of it. */
    fun openMapMenu(at: RelativePoint)
    fun explainView()
    fun toggleReviewed(id: String)

    /** Clicked, moved or zoomed, or used with the keyboard. */
    fun used()
}

fun createMapView(parent: Disposable, events: MapEvents, browserAvailable: Boolean = JBCefApp.isSupported()): MapView {
    val view = if (browserAvailable) BrowserMapView(events) else TreeMapView(events)
    Disposer.register(parent, view)
    return view
}
