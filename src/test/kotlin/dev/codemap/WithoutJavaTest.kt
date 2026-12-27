package dev.codemap

import com.intellij.testFramework.ExtensionTestUtil
import com.intellij.testFramework.PlatformTestUtil
import com.intellij.testFramework.fixtures.BasePlatformTestCase
import dev.codemap.analysis.LANGUAGES
import dev.codemap.analysis.canMap
import dev.codemap.changes.Scope
import dev.codemap.ui.CodeMapListener
import dev.codemap.ui.CodeMapService
import dev.codemap.view.Projection
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.net.URI
import java.util.zip.ZipFile

/** What an IDE without the Java plugin, such as WebStorm, must be able to do. Tests always run with that plugin. */
class WithoutJavaTest {
    /** Only these may use the plugins of a language. They are reached through `codemap-java.xml` and the files like it alone. */
    private val javaOnly = Regex("""(Java\w*|Kotlin\w*|Groovy\w*|SharesJavaModel|LookHardKt|CallRule|Checks|EntryPointsKt|Mapping)(\$.*)?\.class""")

    @Test fun `nothing outside the language files needs the plugin of a language`() {
        val place = CodeMapService::class.java.getResource("CodeMapService.class")!!.toString()
        val inside = "dev/codemap/ui/CodeMapService.class"
        val classes = if (place.startsWith("jar:")) {
            ZipFile(File(URI(place.removePrefix("jar:").substringBefore("!")))).use { zip ->
                zip.entries().asSequence().filter { it.name.endsWith(".class") }.associate { it.name.substringAfterLast('/') to zip.getInputStream(it).readBytes() }
            }
        } else File(URI(place.removeSuffix(inside))).walk().filter { it.extension == "class" }.associate { it.name to it.readBytes() }
        assertTrue("${classes.size} classes at $place", classes.size > 100)
        fun fromLanguagePlugin(name: String) = javaClass.classLoader.getResource("$name.class")?.toString()?.let { "/plugins/java/" in it || name.startsWith("org/jetbrains/kotlin/") || name.startsWith("org/jetbrains/plugins/groovy/") } == true
        assertTrue("The check finds Java classes", fromLanguagePlugin("com/intellij/psi/PsiMethod"))
        assertTrue("The check finds Kotlin classes", fromLanguagePlugin("org/jetbrains/kotlin/psi/KtFile"))

        assertTrue("The check finds Groovy classes", fromLanguagePlugin("org/jetbrains/plugins/groovy/lang/psi/GroovyFile"))

        val names = Regex("""(com/intellij|org/jetbrains/kotlin|org/jetbrains/plugins/groovy)/[\w/$]+""")
        fun uses(bytes: ByteArray) = names.findAll(String(bytes, Charsets.ISO_8859_1)).map { it.value }.distinct().filter(::fromLanguagePlugin).toList()
        val wrong = classes.filterKeys { !javaOnly.matches(it) }.mapValues { uses(it.value) }.filterValues { it.isNotEmpty() }
        assertEquals(emptyMap<String, List<String>>(), wrong)
    }
}

class NoLanguageTest : BasePlatformTestCase() {
    fun `test the window says which languages it can map`() {
        ExtensionTestUtil.maskExtensions(LANGUAGES, emptyList(), testRootDisposable)
        assertFalse(canMap("shop/Pay.java"))
        var message: String? = null
        CodeMapService.of(project).attach(object : CodeMapListener {
            override fun mapChanged(projection: Projection, fresh: Boolean) = Unit
            override fun select(id: String) = Unit
            override fun messageShown(text: String) { message = text }
            override fun stateChanged() = Unit
        })
        CodeMapService.of(project).mapChanges(Scope.Uncommitted)
        PlatformTestUtil.waitWithEventsDispatching({ "Shown: $message" }, { message.orEmpty().startsWith("Code Map can map Java, Kotlin and Groovy, which need the IDE's own plugins for them.") }, 20)
    }
}
