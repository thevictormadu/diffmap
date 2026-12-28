package dev.diffmap.ui

import com.intellij.openapi.Disposable
import com.intellij.openapi.util.Disposer
import com.intellij.ui.awt.RelativePoint
import com.intellij.ui.jcef.JBCefApp
import dev.diffmap.view.Picture
import dev.diffmap.view.PictureExplanation
import kotlinx.serialization.Serializable
import javax.swing.JComponent

/** One way of showing a map: the web page, or a tree when the IDE has no web browser. */
interface MapView : Disposable {
    val component: JComponent

    /** Whether calls are drawn as lines, which a large map has too many of. */
    val drawsArrows: Boolean

    /** [fresh] starts a new map. Otherwise every file keeps its place. */
    fun show(picture: Picture, fresh: Boolean)
    fun select(id: String)

    /** Offers to explain the view at the methods in [offer], or nowhere. */
    fun offer(offer: Offer?)

    /** Shows the controls of a walk, or none. False when this view has no place for them. */
    fun walk(card: WalkCard?): Boolean
}

/**
 * Where a walk is, in few words, with the controls that can be used now. [way] leads here, and a place on it can be returned to.
 * While it is [waiting] for a slow lookup, only cancelling is possible.
 * [notEntered] counts the calls that were passed over, and [details] says which, and everything else that did not fit.
 */
@Serializable
data class WalkCard(
    val way: List<Crumb>, val place: String, val notEntered: Int, val details: String, val options: List<Crumb>, val buttons: List<WalkButton>,
    val following: Boolean, val explanation: PictureExplanation?, val waiting: Boolean = false,
)

/** One name on a card. [id] is what a click on it sends back, or null when there is nothing to click. */
@Serializable
data class Crumb(val name: String, val tip: String, val id: String?)

@Serializable
data class WalkButton(val press: String, val tip: String, val enabled: Boolean)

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
    fun walkFrom(id: String)

    /** A control of the walk: the name of a button, `follow`, or `return` or `choose` with a [value]. */
    fun pressWalk(name: String, value: String?)

    /** Clicked, moved or zoomed, or used with the keyboard. */
    fun used()
}

fun createMapView(parent: Disposable, events: MapEvents, browserAvailable: Boolean = JBCefApp.isSupported()): MapView {
    val view = if (browserAvailable) BrowserMapView(events) else TreeMapView(events)
    Disposer.register(parent, view)
    return view
}
