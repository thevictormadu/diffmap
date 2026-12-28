package dev.diffmap

import com.intellij.testFramework.ExtensionTestUtil
import com.intellij.testFramework.PlatformTestUtil
import com.intellij.testFramework.fixtures.BasePlatformTestCase
import dev.diffmap.analysis.LANGUAGES
import dev.diffmap.analysis.canMap
import dev.diffmap.changes.Scope
import dev.diffmap.ui.DiffMapListener
import dev.diffmap.ui.DiffMapService
import dev.diffmap.view.Projection
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.net.URI
import java.util.zip.ZipFile

/** What an IDE without the Java plugin, such as WebStorm, must be able to do. Tests always run with that plugin. */
class WithoutJavaTest {
    /** Only these may use the plugins of a language. They are reached through `diffmap-java.xml` and the files like it alone. */
    private val javaOnly = Regex("""(Java\w*|Kotlin\w*|Groovy\w*|SharesJavaModel|LookHardKt|CallRule|Checks|EntryPointsKt)(\$.*)?\.class""")

    /** These may use the JavaScript plugin, and must also load where there is no Java plugin. */
    private val jsOnly = Regex("""Js[A-Z]\w*(\$.*)?\.class""")

    /** The same for Python. */
    private val pyOnly = Regex("""Py[A-Z]\w*(\$.*)?\.class""")

    @Test fun `nothing outside the language files needs the plugin of a language`() {
        val place = DiffMapService::class.java.getResource("DiffMapService.class")!!.toString()
        val inside = "dev/diffmap/ui/DiffMapService.class"
        val classes = if (place.startsWith("jar:")) {
            ZipFile(File(URI(place.removePrefix("jar:").substringBefore("!")))).use { zip ->
                zip.entries().asSequence().filter { it.name.endsWith(".class") }.associate { it.name.substringAfterLast('/') to zip.getInputStream(it).readBytes() }
            }
        } else File(URI(place.removeSuffix(inside))).walk().filter { it.extension == "class" }.associate { it.name to it.readBytes() }
        assertTrue("${classes.size} classes at $place", classes.size > 100)
        fun fromLanguagePlugin(name: String) = javaClass.classLoader.getResource("$name.class")?.toString()?.let { "/plugins/java/" in it || name.startsWith("org/jetbrains/kotlin/") || name.startsWith("org/jetbrains/plugins/groovy/") } == true
        fun fromJavaScriptPlugin(name: String) = javaClass.classLoader.getResource("$name.class")?.toString()?.contains("/plugins/javascript-plugin/") == true
        fun fromPythonPlugin(name: String) = javaClass.classLoader.getResource("$name.class")?.toString()?.contains("/python-ce/") == true
        assertTrue("The check finds Java classes", fromLanguagePlugin("com/intellij/psi/PsiMethod"))
        assertTrue("The check finds Kotlin classes", fromLanguagePlugin("org/jetbrains/kotlin/psi/KtFile"))

        assertTrue("The check finds Groovy classes", fromLanguagePlugin("org/jetbrains/plugins/groovy/lang/psi/GroovyFile"))

        assertTrue("The check finds JavaScript classes", fromJavaScriptPlugin("com/intellij/lang/javascript/psi/JSFile"))

        assertTrue("The check finds Python classes", fromPythonPlugin("com/jetbrains/python/psi/PyFile"))

        val names = Regex("""(com/intellij|com/jetbrains/python|org/jetbrains/kotlin|org/jetbrains/plugins/groovy)/[\w/$]+""")
        fun uses(bytes: ByteArray, from: (String) -> Boolean) = names.findAll(String(bytes, Charsets.ISO_8859_1)).map { it.value }.distinct().filter(from).toList()
        val wrong = classes.filterKeys { !javaOnly.matches(it) }.mapValues { uses(it.value, ::fromLanguagePlugin) }.filterValues { it.isNotEmpty() } +
            classes.filterKeys { !jsOnly.matches(it) }.mapValues { uses(it.value, ::fromJavaScriptPlugin) }.filterValues { it.isNotEmpty() } +
            classes.filterKeys { !pyOnly.matches(it) }.mapValues { uses(it.value, ::fromPythonPlugin) }.filterValues { it.isNotEmpty() }
        assertEquals(emptyMap<String, List<String>>(), wrong)
        // Naming one of our own files that needs another language's plugin fails there just the same.
        val ours = Regex("""dev/diffmap/\w+/([\w$]+)""")
        fun naming(own: Regex, vararg others: Regex) = classes.filterKeys(own::matches).mapValues { (_, bytes) ->
            ours.findAll(String(bytes, Charsets.ISO_8859_1)).map { it.groupValues[1] + ".class" }.filter { name -> others.any { it.matches(name) } }.toSet()
        }.filterValues { it.isNotEmpty() }
        assertEquals(emptyMap<String, Set<String>>(), naming(jsOnly, javaOnly, pyOnly) + naming(pyOnly, javaOnly, jsOnly) + naming(javaOnly, jsOnly, pyOnly))
    }
}

class NoLanguageTest : BasePlatformTestCase() {
    fun `test the window says which languages it can map`() {
        ExtensionTestUtil.maskExtensions(LANGUAGES, emptyList(), testRootDisposable)
        assertFalse(canMap("shop/Pay.java"))
        var message: String? = null
        DiffMapService.of(project).attach(object : DiffMapListener {
            override fun mapChanged(projection: Projection, fresh: Boolean) = Unit
            override fun select(id: String) = Unit
            override fun messageShown(text: String) { message = text }
            override fun stateChanged() = Unit
        })
        DiffMapService.of(project).mapChanges(Scope.Uncommitted)
        PlatformTestUtil.waitWithEventsDispatching({ "Shown: $message" }, { message.orEmpty().startsWith("DiffMap can map Java, Kotlin, Groovy, JavaScript, TypeScript and Python, which need the IDE's own plugins for them, and C# in Rider.") }, 20)
    }
}
