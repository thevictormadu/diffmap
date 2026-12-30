package dev.diffmap

import com.intellij.openapi.actionSystem.KeepPopupOnPerform
import com.intellij.openapi.options.ConfigurationException
import com.intellij.openapi.ui.ComboBox
import com.intellij.testFramework.PlatformTestUtil
import com.intellij.testFramework.fixtures.BasePlatformTestCase
import com.intellij.ui.components.JBScrollPane
import com.intellij.util.ui.UIUtil
import com.intellij.util.xmlb.XmlSerializer
import dev.diffmap.changes.changedLines
import dev.diffmap.explain.Compared
import dev.diffmap.explain.Connection
import dev.diffmap.explain.FakeProvider
import dev.diffmap.explain.Missing
import dev.diffmap.explain.Skipped
import dev.diffmap.explain.Summary
import dev.diffmap.explain.SummaryItem
import dev.diffmap.explain.Tool
import dev.diffmap.explain.Unasked
import dev.diffmap.explain.tryOut
import dev.diffmap.ui.Automatic
import dev.diffmap.ui.ExplainConfigurable
import dev.diffmap.ui.ExplainSettings
import dev.diffmap.ui.Pick
import dev.diffmap.ui.SummaryView
import dev.diffmap.ui.TaskResult
import dev.diffmap.ui.resultPanel
import dev.diffmap.ui.summaryPanel
import kotlinx.coroutines.runBlocking
import java.awt.Component
import java.awt.Container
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

    fun `test explanations are offered until they are turned off, and again after agreeing`() {
        val connection = Connection(FakeProvider("good", mutableListOf()), Tool("x"))
        assertTrue(settings.offers(project))
        settings.turnOff(project)
        assertFalse(settings.offers(project))
        settings.consentOf(project).give(connection)
        assertTrue(settings.offers(project))

        val page = ExplainConfigurable()
        val box = UIUtil.findComponentsOfType(page.createComponent(), javax.swing.JCheckBox::class.java).single { it.text.startsWith("Offer") }
        box.isSelected = false
        assertTrue(page.isModified)
        page.apply()
        assertFalse(settings.offers(project))
        assertTrue("Consent is another matter", settings.isOn(project))
        settings.turnOff(project)
        box.isSelected = true
        page.apply()
        assertTrue("Switching it on is for every project", settings.offers(project))
        page.disposeUIResources()
    }

    fun `test starting automatically has its own consent, which survives a restart and can be taken back`() {
        val connection = Connection(FakeProvider("good", mutableListOf()), Tool("x"))
        val page = ExplainConfigurable()
        val boxes = UIUtil.findComponentsOfType(page.createComponent(), javax.swing.JCheckBox::class.java)
        fun box(start: String) = boxes.single { it.text.startsWith(start) }
        assertFalse("Off until it is chosen", box("Summarise").isSelected || box("Explain changed").isSelected)
        box("Summarise").isSelected = true
        assertTrue(page.isModified)
        page.apply()
        assertEquals(setOf(Automatic.SUMMARY), settings.automaticIn(project))

        settings.consentOf(project).give(connection)
        val summary = settings.automaticConsentOf(project, setOf(Automatic.SUMMARY))
        assertFalse(summary.givenTo(connection))
        summary.give(connection)
        val restarted = ExplainSettings().apply { loadState(XmlSerializer.deserialize(XmlSerializer.serialize(settings.state), ExplainSettings.Values::class.java)) }
        assertTrue(restarted.automaticConsentOf(project, setOf(Automatic.SUMMARY)).givenTo(connection))
        assertFalse("Each kind is agreed to on its own", restarted.automaticConsentOf(project, Automatic.entries.toSet()).givenTo(connection))
        assertFalse("And each tool", summary.givenTo(Connection(connection.provider, Tool("y"))))

        settings.stopAutomatic(project)
        assertFalse(summary.givenTo(connection))
        assertEmpty(settings.automaticIn(project))
        assertTrue("What the developer asks for is another matter", settings.consentOf(project).givenTo(connection))
        box("Explain changed").isSelected = true
        page.apply()
        assertEquals("Switching one on is for every project", Automatic.entries.toSet(), settings.automaticIn(project))
        summary.give(connection)
        settings.turnOff(project)
        assertFalse(summary.givenTo(connection))

        box("Show what").doClick()
        assertFalse(box("Summarise").isEnabled)
        page.apply()
        settings.consentOf(project).give(connection)
        assertEmpty("Everything is shown first", settings.automaticIn(project))
        page.disposeUIResources()
    }

    fun `test the connection test sends only the made-up method`() {
        val sent = mutableListOf<String>()
        assertEquals("Explains Sample#add(int, int).", runBlocking { tryOut(Connection(FakeProvider("good", sent), Tool("x"))) })
        assertTrue(sent.single().endsWith("### Method: Sample#add(int, int)\nint add(int a, int b) {\n    return a + b;\n}\n"))
    }

    fun `test only the providers know which tools exist`() {
        val source = File(System.getProperty("diffmap.samples")).resolveSibling("src/main")
        val telling = source.walk().filter { it.isFile && it.parentFile.name != "providers" }
            .filter { file -> file.readText().let { it.contains("claude", ignoreCase = true) || it.contains("copilot", ignoreCase = true) } }
        assertEquals(emptyList<File>(), telling.toList())
    }

    fun `test only the lines that differ are cut out, with a few around them`() {
        val old = (1..20).joinToString("\n", postfix = "\n") { "line $it" }
        val new = old.replace("line 5\n", "line five\n").replace("line 6\n", "").replace("line 19\n", "line 19\nadded\n")
        assertEquals(
            listOf("…", " line 2", " line 3", " line 4", "-line 5", "-line 6", "+line five", " line 7", " line 8", " line 9", "…", " line 17", " line 18", " line 19", "+added", " line 20"),
            changedLines(old, new).lines(),
        )
        assertEquals("", changedLines(old, old.replace("\n", "\r\n")))
        assertEquals("+a\n+b", changedLines("", "a\nb\n"))
        assertEquals("-a\n-b", changedLines("a\nb\n", ""))
        assertEquals(" a\n-b", changedLines("a\nb\n", "a\n"))
        assertEquals(" a\n+b", changedLines("a\n", "a\nb"))
    }

    fun `test a comparison is shown as questions, with what was not seen`() {
        val compared = Compared("Fake", listOf(Missing("a limit", "Is there a limit?")), listOf(Unasked("A#a()", "Why a?")), 1, listOf(Skipped("x", "matches the exclude list")))
        val opened = mutableListOf<String>()
        val panel = resultPanel(TaskResult(compared, mapOf("A#a()" to "A.a()"), 2, emptySet()), outOfDate = true) { opened += it }
        val text = UIUtil.findComponentsOfType(panel, javax.swing.JTextArea::class.java).joinToString("\n") { it.text }
        for (part in listOf("AI comparison · Fake", "The change is different now", "Is there a limit?", "Task: “a limit”", "Why a?", "1 left out: matches the exclude list", "2 changed files not Java", "1 answer about code that is not in the change")) {
            assertTrue("$part in $text", part in text)
        }
        UIUtil.findComponentOfType(panel, com.intellij.ui.components.ActionLink::class.java)!!.doClick()
        assertEquals(listOf("A#a()"), opened)
    }

    fun `test a summary links to its code, and says when it is out of date and what was not seen`() {
        val ids = (1..5).map { "A#m$it()" }
        val summary = Summary("h", "Fake", "Adds limits.", listOf(SummaryItem("Limits orders.", ids)), ids.associateWith { it.replace('#', '.') }, "2 changed files not sent.")
        val opened = mutableListOf<String>()
        var again = 0
        val panel = summaryPanel(SummaryView(summary, outOfDate = true), { it != ids[1] }, { again++ }) { opened += it }
        val text = UIUtil.findComponentsOfType(panel, javax.swing.JTextArea::class.java).joinToString("\n") { it.text }
        for (part in listOf("AI summary · Fake", "Out of date", "Adds limits.", "Limits orders.", "2 changed files not sent.")) assertTrue("$part in $text", part in text)
        fun links() = UIUtil.findComponentsOfType(panel, com.intellij.ui.components.ActionLink::class.java).filter { it.isVisible }
        assertEquals("What left the map is no link", listOf("A.m1()", "A.m3()", "Show 2 more", "Summarise again"), links().map { it.text })
        assertEquals("A name that is cut off can be read", listOf("A.m1()", "A.m3()", null, null), links().map { it.toolTipText })
        links().first().doClick()
        links().single { it.text == "Show 2 more" }.doClick()
        assertEquals(listOf("A.m1()", "A.m3()", "A.m4()", "A.m5()", "Summarise again"), links().map { it.text })
        links().last().doClick()
        assertEquals(listOf(ids[0]), opened)
        assertEquals(1, again)
    }

    fun `test a long summary opens at its top`() {
        val items = (1..30).map { SummaryItem("Does thing $it.", emptyList()) }
        val panel = summaryPanel(SummaryView(Summary("h", "Fake", "Does a lot.", items, emptyMap(), "2 changed files not sent."), outOfDate = false), { true }, { }) { }
        val scroll = JBScrollPane(panel).apply { setSize(420, 380) }
        fun layOut(part: Component) {
            part.doLayout()
            (part as? Container)?.components?.forEach(::layOut)
        }
        layOut(scroll)
        // What the texts do once they have a size comes later.
        PlatformTestUtil.dispatchAllEventsInIdeEventQueue()
        assertTrue("It is long enough to scroll", panel.height > scroll.viewport.height)
        assertEquals(0, scroll.viewport.viewPosition.y)
    }
}
