package dev.codemap.ui

import dev.codemap.model.MapJson
import dev.codemap.model.MapModel
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable

/** Messages between the plugin and the page. Mirrors the types in `web/src/main.ts`. */
@Serializable
sealed interface ToPage {
    @Serializable
    @SerialName("theme")
    data class ThemeChanged(val theme: MapTheme) : ToPage

    @Serializable
    @SerialName("model")
    data class ShowModel(val model: MapModel) : ToPage

    @Serializable
    @SerialName("selected")
    data class Selected(val id: String) : ToPage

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
    @SerialName("select")
    data class Select(val id: String) : FromPage

    @Serializable
    @SerialName("failed")
    data class Failed(val message: String) : FromPage

    companion object {
        fun parse(json: String): FromPage = MapJson.decodeFromString(serializer(), json)
    }
}
