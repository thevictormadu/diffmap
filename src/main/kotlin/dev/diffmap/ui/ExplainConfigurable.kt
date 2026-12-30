package dev.diffmap.ui

import com.intellij.openapi.Disposable
import com.intellij.openapi.application.EDT
import com.intellij.openapi.application.ModalityState
import com.intellij.openapi.application.asContextElement
import com.intellij.openapi.components.Service
import com.intellij.openapi.components.service
import com.intellij.openapi.fileChooser.FileChooserDescriptorFactory
import com.intellij.openapi.options.Configurable
import com.intellij.openapi.options.ConfigurationException
import com.intellij.openapi.ui.ComboBox
import com.intellij.openapi.ui.TextFieldWithBrowseButton
import com.intellij.openapi.util.Disposer
import com.intellij.ui.components.JBCheckBox
import com.intellij.ui.components.JBTextArea
import com.intellij.ui.components.JBTextField
import com.intellij.ui.dsl.builder.AlignX
import com.intellij.ui.dsl.builder.panel
import com.intellij.util.execution.ParametersListUtil
import com.intellij.util.ui.UIUtil
import dev.diffmap.explain.Connection
import dev.diffmap.explain.Excludes
import dev.diffmap.explain.ExplanationException
import dev.diffmap.explain.ExplanationProvider
import dev.diffmap.explain.Tool
import dev.diffmap.explain.providers.PROVIDERS
import dev.diffmap.explain.tryOut
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import javax.swing.JButton
import javax.swing.JComponent

@Service(Service.Level.APP)
private class SettingsScope(val scope: CoroutineScope)

/** Settings > Tools > DiffMap. Nothing here is chosen for the developer. */
class ExplainConfigurable : Configurable {
    private class Choice(val provider: ExplanationProvider?, private val text: String) {
        override fun toString() = text
    }

    private val settings = ExplainSettings.get()
    private var page: Page? = null

    override fun getDisplayName() = "DiffMap"

    override fun createComponent(): JComponent = Page().also { page = it }.component

    override fun isModified() = page?.isModified() == true
    override fun reset() = page?.reset() ?: Unit
    override fun apply() = page?.apply() ?: Unit

    override fun disposeUIResources() {
        page?.let(Disposer::dispose)
        page = null
    }

    private inner class Page : Disposable {
        private val paths = mutableMapOf<String, String>()
        private var shown: ExplanationProvider? = null
        private var test: Job? = null

        private val found = PROVIDERS.associateWith { it.find() }
        private val tool = ComboBox((listOf(Choice(null, "None")) + PROVIDERS.map { provider ->
            Choice(provider, provider.name + if (provider.takesArguments || found[provider] != null) "" else " (not found)")
        }).toTypedArray())
        private val path = TextFieldWithBrowseButton().apply {
            addBrowseFolderListener(null, FileChooserDescriptorFactory.createSingleFileNoJarsDescriptor().withTitle("Choose the Program"))
        }
        private val arguments = JBTextField()
        private val excludes = JBTextArea(5, 40)
        private val alwaysShow = JBCheckBox("Show what will be sent every time")
        private val offer = JBCheckBox("Offer explanations on the map")
        private val autoSummary = JBCheckBox("Summarise the change when a map opens")
        private val autoMethods = JBCheckBox("Explain changed methods when a map opens")
        private val testButton = JButton("Test Connection")
        private val result = WrappingText()

        val component = panel {
            group("Explanations") {
                row { cell(offer).comment("Shows a bulb on methods that have no explanation, the menu items to explain them, and the button for a summary of the change.") }
                row("Explain with:") { cell(tool) }
                row("Program:") { cell(path).align(AlignX.FILL).comment("The full path. It is started directly, not through a shell.") }
                row("Arguments:") {
                    cell(arguments).align(AlignX.FILL).comment("For a custom command, which reads the prompt from stdin and writes JSON to stdout. DiffMap cannot limit what this tool reads or runs, so use its own arguments for that.")
                }
                row {
                    cell(testButton).comment("Sends one made-up method, never your code.")
                }
                row { cell(result).align(AlignX.FILL) }
            }
            group("Start Automatically") {
                row { cell(autoSummary) }
                row {
                    cell(autoMethods).comment("At most $MAX_AUTOMATIC methods for each map. Only what is missing is asked for, when a map of changes opens or is refreshed. Each project asks once first. Not possible while everything is shown before it is sent.")
                }
            }
            group("What May Be Sent") {
                row { cell(alwaysShow) }
                row { label("Never send files that match:") }
                row {
                    scrollCell(excludes).align(AlignX.FILL)
                        .comment("One pattern on each line, such as <code>*Secret*.java</code> or <code>/src/main/java/com/shop/vault/</code>")
                }
                row {
                    comment("Each project asks before its code is sent for the first time. Your tool’s own rules about excluded files may not cover code sent this way, so list those files here too.")
                }
            }
        }

        init {
            tool.addActionListener { show((tool.selectedItem as Choice).provider) }
            alwaysShow.addActionListener { updateAutomatic() }
            offer.addActionListener { updateAutomatic() }
            testButton.addActionListener { if (test?.isActive == true) test?.cancel() else runTest() }
            reset()
        }

        private fun updateAutomatic() = listOf(autoSummary, autoMethods).forEach { it.isEnabled = offer.isSelected && !alwaysShow.isSelected }

        /** Each tool keeps its own path. One that was found is filled in, but only once its tool is chosen. */
        private fun show(provider: ExplanationProvider?) {
            remember()
            shown = provider
            path.text = provider?.let { paths[it.id]?.ifBlank { null } ?: found[it] }.orEmpty()
            path.isEnabled = provider != null
            arguments.isEnabled = provider?.takesArguments == true
            testButton.isEnabled = provider != null
            say("", failed = false)
        }

        private fun remember() {
            shown?.let { paths[it.id] = path.text.trim() }
        }

        private fun edited() = ExplainSettings.Values().also {
            remember()
            it.provider = shown?.id.orEmpty()
            it.paths = paths.filterValues { path -> path.isNotEmpty() }.toMutableMap()
            it.arguments = arguments.text.trim()
            it.excludes = excludes.text.trim()
            it.alwaysShow = alwaysShow.isSelected
            it.consents = settings.state.consents
            it.offer = offer.isSelected
            // Switching it on again is for every project.
            it.offIn = if (offer.isSelected && !settings.state.offer) mutableSetOf() else settings.state.offIn
            it.autoSummary = autoSummary.isSelected
            it.autoMethods = autoMethods.isSelected
            it.autoConsents = settings.state.autoConsents
            val switchedOn = it.autoSummary && !settings.state.autoSummary || it.autoMethods && !settings.state.autoMethods
            it.autoOffIn = if (switchedOn) mutableSetOf() else settings.state.autoOffIn
        }

        fun isModified(): Boolean {
            val new = edited()
            val old = settings.state
            return new.provider != old.provider || new.paths != old.paths || new.arguments != old.arguments ||
                new.excludes != old.excludes || new.alwaysShow != old.alwaysShow || new.offer != old.offer ||
                new.autoSummary != old.autoSummary || new.autoMethods != old.autoMethods
        }

        fun reset() {
            val values = settings.state
            shown = null
            paths.clear()
            paths += values.paths
            arguments.text = values.arguments
            excludes.text = values.excludes
            alwaysShow.isSelected = values.alwaysShow
            offer.isSelected = values.offer
            autoSummary.isSelected = values.autoSummary
            autoMethods.isSelected = values.autoMethods
            updateAutomatic()
            tool.selectedIndex = PROVIDERS.indexOfFirst { it.id == values.provider } + 1
            show((tool.selectedItem as Choice).provider)
        }

        fun apply() {
            val new = edited()
            if (shown != null) pathProblem()?.let { throw ConfigurationException(it) }
            Excludes.problem(new.excludes)?.let { throw ConfigurationException(it) }
            settings.loadState(new)
            DiffMapService.settingsChanged()
        }

        private fun pathProblem(): String? = when {
            path.text.isBlank() -> "Enter the full path of the program."
            !File(path.text.trim()).isAbsolute -> "The path must be a full path, starting with ${File.separator}."
            else -> null
        }

        private fun runTest() {
            val provider = shown ?: return
            pathProblem()?.let { return say(it, failed = true) }
            val connection = Connection(provider, Tool(path.text.trim(), if (provider.takesArguments) ParametersListUtil.parse(arguments.text) else emptyList()))
            say("Asking ${provider.name}…", failed = false)
            testButton.text = "Stop"
            val modality = ModalityState.stateForComponent(component).asContextElement()
            test = service<SettingsScope>().scope.launch(Dispatchers.Default) {
                val (text, failed) = try {
                    "It works. It said: “${tryOut(connection)}”" to false
                } catch (e: ExplanationException) {
                    e.message!! to true
                }
                withContext(Dispatchers.EDT + modality) { say(text, failed) }
            }.also { job ->
                job.invokeOnCompletion { error ->
                    service<SettingsScope>().scope.launch(Dispatchers.EDT + modality) {
                        testButton.text = "Test Connection"
                        if (error != null) say("Stopped.", failed = false)
                    }
                }
            }
        }

        private fun say(text: String, failed: Boolean) {
            result.text = text
            result.foreground = if (failed) UIUtil.getErrorForeground() else UIUtil.getLabelForeground()
        }

        override fun dispose() {
            test?.cancel()
        }
    }
}
