package dev.diffmap.ui

import com.intellij.openapi.editor.colors.EditorColorsManager
import com.intellij.ui.ColorUtil
import com.intellij.ui.JBColor
import com.intellij.util.ui.JBUI
import com.intellij.util.ui.UIUtil
import kotlinx.serialization.Serializable

/** The IDE's current colours, passed to the page as CSS variables of the same names. */
@Serializable
data class MapTheme(val dark: Boolean, val colors: Map<String, String>, val fontFamily: String) {
    companion object {
        /** The same as `--flag` in `style.css`. */
        val flagColor = JBColor(0x8f5400, 0xe8b04f)

        fun current(): MapTheme = MapTheme(
            dark = !JBColor.isBright(),
            colors = mapOf(
                "background" to UIUtil.getPanelBackground(),
                "surface" to EditorColorsManager.getInstance().globalScheme.defaultBackground,
                "foreground" to UIUtil.getLabelForeground(),
                "muted" to UIUtil.getContextHelpForeground(),
                "border" to JBColor.border(),
                "focus" to JBUI.CurrentTheme.Focus.focusColor(),
                "link" to JBUI.CurrentTheme.Link.Foreground.ENABLED,
            ).mapValues { ColorUtil.toHtmlColor(it.value) },
            fontFamily = UIUtil.getLabelFont().family,
        )
    }
}
