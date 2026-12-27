package dev.codemap

import com.intellij.openapi.actionSystem.KeepPopupOnPerform
import com.intellij.openapi.options.ConfigurationException
import com.intellij.openapi.ui.ComboBox
import com.intellij.testFramework.fixtures.BasePlatformTestCase
import com.intellij.util.ui.UIUtil
import com.intellij.util.xmlb.XmlSerializer
import dev.codemap.explain.Connection
import dev.codemap.explain.FakeProvider
import dev.codemap.explain.Tool
import dev.codemap.explain.tryOut
import dev.codemap.ui.ExplainConfigurable
import dev.codemap.ui.ExplainSettings
import dev.codemap.ui.Pick
import kotlinx.coroutines.runBlocking
import java.io.File

class ExplainWindowTest : BasePlatformTestCase() {
    private val settings get() = ExplainSettings.get()

    override fun tearDown() {
        try {
            settings.loadState(ExplainSettings.Values())
        } finally {
            super.tearDown()
        }
    }

    fun `test nothing is chosen until the developer chooses`() {
        assertNull(ExplainSettings().connection())
        val page = ExplainConfigurable()
        page.createComponent()
        assertFalse(page.isModified)
        page.disposeUIResources()
    }

    fun `test one click on a choice closes its menu`() {
        val choice = Pick("feature/my_branch", { false }, "7 steps") { }.templatePresentation
        assertEquals("An underscore is part of the name", "feature/my_branch", choice.text)
        assertEquals(KeepPopupOnPerform.Never, choice.keepPopupOnPerform)
    }

    fun `test the settings page keeps a tool with its path`() {
        val page = ExplainConfigurable()
        val component = page.createComponent()
        val tools = UIUtil.findComponentOfType(component, ComboBox::class.java)!!
        tools.selectedIndex = tools.itemCount - 1
        assertTrue(page.isModified)
        try {
            page.apply()
            fail("A tool needs a path")
        } catch (e: ConfigurationException) {
            assertNull(settings.connection())
        }
        val path = UIUtil.findComponentsOfType(component, com.intellij.openapi.ui.TextFieldWithBrowseButton::class.java).single()
        path.text = "/opt/my-tool"
        page.apply()
        assertFalse(page.isModified)
        assertEquals(Tool("/opt/my-tool"), settings.connection()!!.tool)
        page.disposeUIResources()
    }

    fun `test consent survives a restart, holds no path and can be taken back`() {
        val connection = Connection(FakeProvider("good", mutableListOf()), Tool("/private/place/tool"))
        val consent = settings.consentOf(project)
        assertFalse(consent.givenTo(connection))
        consent.give(connection)
        val saved = XmlSerializer.serialize(settings.state)
        val restarted = ExplainSettings().apply { loadState(XmlSerializer.deserialize(saved, ExplainSettings.Values::class.java)) }
        assertTrue(restarted.consentOf(project).givenTo(connection))
        assertFalse(restarted.state.consents.any { "place" in it })
        assertFalse(consent.givenTo(Connection(connection.provider, Tool("/private/place/other"))))
        restarted.turnOff(project)
        assertFalse(restarted.isOn(project))
    }

    fun `test the connection test sends only the made-up method`() {
        val sent = mutableListOf<String>()
        assertEquals("Explains Sample#add(int, int).", runBlocking { tryOut(Connection(FakeProvider("good", sent), Tool("x"))) })
        assertTrue(sent.single().endsWith("### Method: Sample#add(int, int)\nint add(int a, int b) {\n    return a + b;\n}\n"))
    }

    fun `test only the providers know which tools exist`() {
        val source = File(System.getProperty("codemap.samples")).resolveSibling("src/main")
        val telling = source.walk().filter { it.isFile && it.parentFile.name != "providers" }
            .filter { file -> file.readText().let { it.contains("claude", ignoreCase = true) || it.contains("copilot", ignoreCase = true) } }
        assertEquals(emptyList<File>(), telling.toList())
    }
}
