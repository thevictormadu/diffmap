package dev.codemap.ui

import dev.codemap.model.MapJson
import dev.codemap.view.Picture
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable

/** Messages between the plugin and the page. Mirrors the types in `web/src/main.ts`. */
@Serializable
sealed interface ToPage {
    @Serializable
    @SerialName("theme")
    data class ThemeChanged(val theme: MapTheme) : ToPage

    /** [fresh] starts a new map. Otherwise every file keeps its place. */
    @Serializable
    @SerialName("picture")
    data class ShowPicture(val picture: Picture, val fresh: Boolean) : ToPage

    @Serializable
    @SerialName("select")
    data class Select(val id: String) : ToPage

    @Serializable
    @SerialName("zoom")
    data class ZoomBy(val step: Zoom) : ToPage

    fun toJson(): String = MapJson.encodeToString(serializer(), this)
}

@Serializable
enum class Zoom {
    @SerialName("in") IN,
    @SerialName("out") OUT,
    @SerialName("fit") FIT,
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
    data class More(val id: String, val direction: String) : FromPage

    @Serializable
    @SerialName("action")
    data class Action(val id: String, val action: String, val x: Double, val y: Double) : FromPage

    @Serializable
    @SerialName("menu")
    data class Menu(val id: String, val x: Double, val y: Double) : FromPage

    @Serializable
    @SerialName("callers")
    data class Callers(val id: String, val x: Double, val y: Double) : FromPage

    @Serializable
    @SerialName("arrow")
    data class Arrow(val id: String, val x: Double, val y: Double) : FromPage

    @Serializable
    @SerialName("tick")
    data class Tick(val id: String) : FromPage

    companion object {
        fun parse(json: String): FromPage = MapJson.decodeFromString(serializer(), json)
    }
}
