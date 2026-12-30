package dev.diffmap.ui

import com.intellij.openapi.project.Project
import com.intellij.openapi.ui.DialogWrapper
import com.intellij.openapi.util.text.StringUtil
import com.intellij.ui.components.JBLabel
import com.intellij.ui.components.JBScrollPane
import com.intellij.ui.components.JBTextArea
import com.intellij.util.ui.JBUI
import dev.diffmap.explain.Preview
import dev.diffmap.explain.Skipped
import dev.diffmap.view.count
import java.awt.BorderLayout
import javax.swing.JComponent
import javax.swing.JPanel

/** Shows exactly what would be sent. Sending needs a click on the button, which is not the default one. */
internal class PreviewDialog(project: Project, private val preview: Preview, private val first: Boolean, private val automatic: Set<Automatic> = emptySet()) : DialogWrapper(project) {
    init {
        title = "Send This Code to ${preview.connection.provider.name}?"
        setOKButtonText(if (automatic.isNotEmpty()) "Send, and Do This Automatically" else if (first) "Send, and Allow for This Project" else "Send")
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
            add(JBLabel(describe(preview, first, automatic)).apply { setAllowAutoWrapping(true) }, BorderLayout.NORTH)
            add(JBScrollPane(text), BorderLayout.CENTER)
            preferredSize = JBUI.size(720, 520)
        }
    }

    override fun getPreferredFocusedComponent() = getButton(cancelAction)
}

internal fun describe(preview: Preview, first: Boolean, automatic: Set<Automatic> = emptySet()): String = listOfNotNull(
    "This is everything that leaves this IDE. It goes to ${StringUtil.escapeXmlEntities(preview.connection.tool.path)}, which passes it on to its own service under your sign-in there.",
    if (automatic.isNotEmpty()) "After this, DiffMap sends ${sentBy(automatic)} of this project by itself when a map of changes opens or is refreshed, without showing it first. You can stop that in the menu of the DiffMap window."
    else if (first) "After this, DiffMap can send methods you ask about from this project without asking again. You can turn that off in the menu of the DiffMap window." else null,
    preview.masked.takeIf { it > 0 }?.let { "${count(it, "likely secret")} replaced with ***. Check for any that were missed." }
        ?: "No likely secrets were found. Check for any that were missed.",
    skippedText(preview.skipped),
).joinToString(" ", "<html>", "</html>")

private fun sentBy(automatic: Set<Automatic>) = automatic.joinToString(" and ") {
    when (it) {
        Automatic.SUMMARY -> "the changed lines and commit messages"
        Automatic.METHODS -> "the code of changed methods"
    }
}

/** Says how many were left out and why, such as `2 left out: matches the exclude list`. */
internal fun skippedText(skipped: List<Skipped>): String? =
    skipped.groupingBy { it.reason }.eachCount().map { (reason, n) -> "$n left out: $reason." }.joinToString(" ").ifEmpty { null }
