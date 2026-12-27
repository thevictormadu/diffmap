package dev.codemap.ui

import com.intellij.openapi.project.Project
import com.intellij.openapi.ui.DialogWrapper
import com.intellij.openapi.util.text.StringUtil
import com.intellij.ui.components.JBLabel
import com.intellij.ui.components.JBScrollPane
import com.intellij.ui.components.JBTextArea
import com.intellij.util.ui.JBUI
import dev.codemap.explain.Preview
import dev.codemap.explain.Skipped
import dev.codemap.view.count
import java.awt.BorderLayout
import javax.swing.JComponent
import javax.swing.JPanel

/** Shows exactly what would be sent. Sending needs a click on the button, which is not the default one. */
internal class PreviewDialog(project: Project, private val preview: Preview, private val first: Boolean) : DialogWrapper(project) {
    init {
        title = "Send This Code to ${preview.connection.provider.name}?"
        setOKButtonText(if (first) "Send, and Allow for This Project" else "Send")
        init()
        rootPane.defaultButton = null
    }

    override fun createCenterPanel(): JComponent {
        val text = JBTextArea(preview.prompts.joinToString("\n\n―――――――― next request ――――――――\n\n")).apply {
            isEditable = false
            lineWrap = true
            wrapStyleWord = true
            font = JBUI.Fonts.create("Monospaced", 12)
            caretPosition = 0
            accessibleContext.accessibleName = "What will be sent"
        }
        return JPanel(BorderLayout(0, JBUI.scale(8))).apply {
            add(JBLabel(describe(preview, first)).apply { setAllowAutoWrapping(true) }, BorderLayout.NORTH)
            add(JBScrollPane(text), BorderLayout.CENTER)
            preferredSize = JBUI.size(720, 520)
        }
    }

    override fun getPreferredFocusedComponent() = getButton(cancelAction)
}

internal fun describe(preview: Preview, first: Boolean): String = listOfNotNull(
    "This is everything that leaves this IDE. It goes to ${StringUtil.escapeXmlEntities(preview.connection.tool.path)}, which passes it on to its own service under your sign-in there.",
    if (first) "After this, Code Map can send methods you ask about from this project without asking again. You can turn that off in the menu of the Code Map window." else null,
    preview.masked.takeIf { it > 0 }?.let { "${count(it, "likely secret")} replaced with ***. Check for any that were missed." }
        ?: "No likely secrets were found. Check for any that were missed.",
    skippedText(preview.skipped),
).joinToString(" ", "<html>", "</html>")

/** Says how many were left out and why, such as `2 left out: matches the exclude list`. */
internal fun skippedText(skipped: List<Skipped>): String? =
    skipped.groupingBy { it.reason }.eachCount().map { (reason, n) -> "$n left out: $reason." }.joinToString(" ").ifEmpty { null }
