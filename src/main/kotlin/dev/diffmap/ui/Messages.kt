package dev.diffmap.ui

import dev.diffmap.model.MapJson
import dev.diffmap.view.Picture
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable

/** Messages between the plugin and the page. Mirrors the types in `web/src/main.ts`. */
@Serializable
sealed interface ToPage {
    @Serializable
    @SerialName("theme")
    data class ThemeChanged(val theme: MapTheme) : ToPage

    /** The logos of the AI tools by their names, as SVG path data. */
    @Serializable
    @SerialName("logos")
    data class ShowLogos(val logos: Map<String, String>) : ToPage

    /** [fresh] starts a new map. Otherwise every file keeps its place. */
    @Serializable
    @SerialName("picture")
    data class ShowPicture(val picture: Picture, val fresh: Boolean) : ToPage

    @Serializable
    @SerialName("select")
    data class Select(val id: String) : ToPage

    @Serializable
    @SerialName("offer")
    data class ShowOffer(val offer: Offer?) : ToPage

    @Serializable
    @SerialName("walk")
    data class ShowWalk(val card: WalkCard?) : ToPage

    /** Makes the map [by] times as large, and keeps the point where it is. */
    @Serializable
    @SerialName("zoom")
    data class Zoom(val by: Double, val x: Int, val y: Int) : ToPage

    fun toJson(): String = MapJson.encodeToString(serializer(), this)
}

@Serializable
sealed interface FromPage {
    @Serializable
    @SerialName("ready")
    data object Ready : FromPage

    @Serializable
    @SerialName("rendered")
    data class Rendered(val methods: Int, val arrows: Int, val millis: Long, val scale: Double) : FromPage

    @Serializable
    @SerialName("failed")
    data class Failed(val message: String) : FromPage

    @Serializable
    @SerialName("open")
    data class Open(val id: String, val focus: Boolean) : FromPage

    @Serializable
    @SerialName("toggle")
    data class Toggle(val id: String) : FromPage

    @Serializable
    @SerialName("more")
    data class More(val id: String, val direction: String, val x: Double, val y: Double) : FromPage

    @Serializable
    @SerialName("hidden")
    data class Hidden(val id: String, val direction: String) : FromPage

    @Serializable
    @SerialName("hiddenChanges")
    data class HiddenChanges(val id: String) : FromPage

    @Serializable
    @SerialName("action")
    data class Action(val id: String, val action: String, val x: Double, val y: Double) : FromPage

    @Serializable
    @SerialName("menu")
    data class Menu(val id: String, val x: Double, val y: Double) : FromPage

    @Serializable
    @SerialName("walk")
    data class Walk(val id: String) : FromPage

    @Serializable
    @SerialName("press")
    data class Press(val name: String, val value: String? = null) : FromPage

    @Serializable
    @SerialName("mapMenu")
    data class MapMenu(val x: Double, val y: Double) : FromPage

    @Serializable
    @SerialName("explain")
    data object Explain : FromPage

    @Serializable
    @SerialName("callers")
    data class Callers(val id: String, val x: Double, val y: Double) : FromPage

    @Serializable
    @SerialName("arrow")
    data class Arrow(val id: String, val x: Double, val y: Double) : FromPage

    @Serializable
    @SerialName("tick")
    data class Tick(val id: String) : FromPage

    /** The hand to show instead of the usual cursor. */
    @Serializable
    @SerialName("hand")
    data class ShowHand(val hand: String?) : FromPage

    /** Sent once for each new map. */
    @Serializable
    @SerialName("used")
    data object Used : FromPage

    companion object {
        fun parse(json: String): FromPage = MapJson.decodeFromString(serializer(), json)
    }
}
