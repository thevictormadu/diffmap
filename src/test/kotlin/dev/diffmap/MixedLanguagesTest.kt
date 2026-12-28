package dev.diffmap

import com.intellij.lang.xml.XMLLanguage
import com.intellij.openapi.project.Project
import com.intellij.openapi.util.TextRange
import com.intellij.openapi.vfs.VfsUtil
import com.intellij.patterns.XmlPatterns
import com.intellij.psi.JavaPsiFacade
import com.intellij.psi.PsiElement
import com.intellij.psi.PsiFile
import com.intellij.psi.PsiFileFactory
import com.intellij.psi.PsiReference
import com.intellij.psi.PsiReferenceBase
import com.intellij.psi.PsiReferenceProvider
import com.intellij.psi.impl.source.resolve.reference.ReferenceProvidersRegistry
import com.intellij.psi.search.GlobalSearchScope
import com.intellij.psi.util.PsiTreeUtil
import com.intellij.psi.xml.XmlAttributeValue
import com.intellij.psi.xml.XmlFile
import com.intellij.psi.xml.XmlTag
import com.intellij.testFramework.PlatformTestUtil
import com.intellij.testFramework.fixtures.JavaCodeInsightFixtureTestCase
import com.intellij.util.ProcessingContext
import dev.diffmap.analysis.CallerSearch
import dev.diffmap.analysis.CaretStart
import dev.diffmap.analysis.CodeClass
import dev.diffmap.analysis.CodeMember
import dev.diffmap.analysis.LANGUAGES
import dev.diffmap.analysis.LanguageAnalyzer
import dev.diffmap.analysis.MapBuilder
import dev.diffmap.analysis.Outgoing
import dev.diffmap.analysis.OutgoingEdge
import dev.diffmap.analysis.Target
import dev.diffmap.analysis.anyOf
import dev.diffmap.analysis.codeMemberOf
import dev.diffmap.analysis.fileBoxId
import dev.diffmap.analysis.languageNames
import dev.diffmap.analysis.lineOf
import dev.diffmap.analysis.tokensOf
import dev.diffmap.changes.ChangeSet
import dev.diffmap.changes.FileChange
import dev.diffmap.changes.Version
import dev.diffmap.model.CallSite
import dev.diffmap.model.Certainty
import dev.diffmap.model.ClassKind
import dev.diffmap.model.EdgeKind
import dev.diffmap.model.MapModel
import dev.diffmap.model.MemberKind
import dev.diffmap.model.Status
import dev.diffmap.view.ViewOptions
import dev.diffmap.view.project
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.future.asCompletableFuture

/**
 * A made-up language beside Java, so that what is shared can be tested before there is a second real one. A `<fun>` is a
 * function, a `<type>` is a class, and `<call to="shop.Pay#run"/>` calls Java.
 */
private class ScriptAnalyzer : LanguageAnalyzer {
    override val name get() = "Script"
    override fun handles(path: String) = path.endsWith(".script.xml")
    override fun parse(project: Project, text: String, path: String): PsiFile = PsiFileFactory.getInstance(project).createFileFromText("Version.script.xml", XMLLanguage.INSTANCE, text)
    override fun classesIn(file: PsiFile): List<CodeClass> {
        val root = (file as? XmlFile)?.rootTag ?: return emptyList()
        return listOf(Box(root)).filter { it.members.isNotEmpty() } + root.findSubTags("type").map(::Box)
    }

    override fun memberOf(declaration: PsiElement) = (declaration as? XmlTag)?.takeIf { it.name == "fun" }?.let(::Function)
    override fun enclosingMember(element: PsiElement) = tags(element).firstOrNull { it.name == "fun" }?.let(::Function)
    override fun enclosingClass(element: PsiElement) = tags(element).firstOrNull { it.name != "fun" && it.name != "call" }?.let(::Box)
    private fun tags(element: PsiElement) = generateSequence(PsiTreeUtil.getParentOfType(element, XmlTag::class.java, false)) { it.parentTag }

    override fun outgoingFrom(member: CodeMember, inProject: (PsiElement) -> Boolean): Outgoing {
        val calls = (member.elements.single() as XmlTag).findSubTags("call").mapIndexedNotNull { i, call ->
            val target = call.getAttribute("to")?.valueElement?.references?.firstNotNullOfOrNull { it.resolve() }?.takeIf(inProject)?.let(::codeMemberOf)
            target?.let { OutgoingEdge(Target.Member(it), EdgeKind.CALLS, i + 1, null, listOf(CallSite(lineOf(call)))) }
        }
        return Outgoing(calls, emptyList(), emptyList())
    }

    override fun findCallers(member: CodeMember, scope: GlobalSearchScope, limit: Int, inProject: (PsiElement) -> Boolean) = CallerSearch(emptyList(), emptySet(), true)
    override fun entryLabel(member: CodeMember) = "Script: ${member.name}"

    class Box(val tag: XmlTag) : CodeClass(
        if (tag.parentTag == null) fileBoxId(tag.containingFile) else "script.${tag.getAttributeValue("name")}",
        if (tag.parentTag == null) fileBoxId(tag.containingFile).substringAfterLast('/') else tag.getAttributeValue("name")!!,
        if (tag.parentTag == null) ClassKind.FILE else ClassKind.CLASS, tag,
    ) {
        override val parent get() = null
        override val header get() = listOf(tag.name)
        override val members get() = tag.findSubTags("fun").map(::Function)
    }

    class Function(tag: XmlTag) : CodeMember(
        "${Box(tag.parentTag!!).id}#${tag.getAttributeValue("name")}()", Box(tag.parentTag!!).id, MemberKind.METHOD, "${tag.getAttributeValue("name")}()", listOf(tag),
    ) {
        override val owner = Box(tag.parentTag!!)
        override val bodyTokens get() = tokensOf(elements.single())
    }
}

private class CallReference(value: XmlAttributeValue) : PsiReferenceBase<XmlAttributeValue>(value, TextRange(value.value.indexOf('#') + 2, value.textLength - 1)) {
    override fun resolve(): PsiElement? = JavaPsiFacade.getInstance(element.project)
        .findClass(element.value.substringBefore('#'), GlobalSearchScope.projectScope(element.project))?.findMethodsByName(element.value.substringAfter('#'), false)?.singleOrNull()
}

class MixedLanguagesTest : JavaCodeInsightFixtureTestCase() {
    private val java = "package shop;\npublic class Pay {\n    public void run() { check(); }\n    void check() { }\n}\n"
    private val before = """<script><fun name="nightly"></fun></script>"""
    private val now = """<script><fun name="nightly"><call to="shop.Pay#run"/></fun><fun name="weekly"/><type name="Job"><fun name="retry"><call to="shop.Pay#run"/></fun></type></script>"""

    override fun setUp() {
        super.setUp()
        LANGUAGES.point.registerExtension(ScriptAnalyzer(), testRootDisposable)
        ReferenceProvidersRegistry.getInstance().getRegistrar(XMLLanguage.INSTANCE).registerReferenceProvider(
            XmlPatterns.xmlAttributeValue("to"),
            object : PsiReferenceProvider() {
                override fun getReferencesByElement(element: PsiElement, context: ProcessingContext): Array<PsiReference> =
                    (element as XmlAttributeValue).let { if ('#' in it.value) arrayOf(CallReference(it)) else PsiReference.EMPTY_ARRAY }
            },
        )
        myFixture.addFileToProject("shop/Pay.java", java)
        myFixture.addFileToProject("jobs/daily.script.xml", now)
    }

    private val root get() = myFixture.tempDirFixture.getFile(".")!!
    private val box get() = map(script()).classes.single { it.kind == ClassKind.FILE }

    private fun script(new: Version? = Version.Working) = FileChange("jobs/daily.script.xml", "jobs/daily.script.xml", Version.Text(before), new)
    private fun pay() = FileChange("shop/Pay.java", "shop/Pay.java", Version.Text(java.replace("check(); }", "}")), Version.Working)

    fun `test one map holds two languages and the arrow between them`() {
        val map = map(script(), pay())
        assertEquals(listOf("Groovy", "Java", "JavaScript/TypeScript", "Kotlin", "Python", "Script"), map.languages.sorted())
        assertEquals(setOf("jobs/daily.script.xml", "shop/Pay.java"), map.files.map { it.path }.toSet())
        val calls = map.edges.map { Triple(it.from.substringAfterLast('/'), it.to, it.certainty) }.toSet()
        assertEquals(
            setOf(
                Triple("daily.script.xml#nightly()", "shop.Pay#run()", Certainty.EXACT), Triple("script.Job#retry()", "shop.Pay#run()", Certainty.EXACT),
                Triple("shop.Pay#run()", "shop.Pay#check()", Certainty.EXACT),
            ),
            calls,
        )
        assertEquals(mapOf("nightly()" to Status.CHANGED, "weekly()" to Status.NEW, "retry()" to Status.NEW, "run()" to Status.CHANGED, "check()" to Status.EXISTING), map.members.associate { it.signature to it.status })
    }

    fun `test a Java change finds its caller in the other language`() {
        val map = map(pay())
        assertEquals(setOf("nightly()", "retry()", "check()", "run()"), map.members.map { it.signature }.toSet())
        assertEquals(2, map.members.single { it.signature == "run()" }.callerCount)
    }

    fun `test code outside any class is in a box named after its file`() {
        assertEquals("daily.script.xml", box.name)
        assertEquals(Status.EXISTING, box.status)
        val home = System.getProperty("user.home")
        assertFalse(box.id, home in box.id)
        val drawn = project(map(script()), ViewOptions()).picture
        assertEquals(setOf("daily.script.xml", "Job"), drawn.classes.map { it.title }.filter { "Pay" !in it }.toSet())
    }

    fun `test the box has the same id in a version held as text`() {
        val staged = map(script(Version.Text(now)))
        assertEquals(box.id, staged.classes.single { it.kind == ClassKind.FILE }.id)
        assertEquals(setOf("nightly()", "weekly()", "retry()"), staged.members.filter { it.status != Status.EXISTING }.map { it.signature }.toSet())
    }

    fun `test the caret, places and code work in the other language`() {
        val builder = MapBuilder(project)
        val file = root.findFileByRelativePath("jobs/daily.script.xml")!!
        val text = VfsUtil.loadText(file)
        assertEquals(CaretStart.Member("${box.id}#nightly()"), background { builder.startAt(file, text.indexOf("call")) })
        assertEquals(listOf("nightly()", "weekly()"), (background { builder.startAt(file, 2) } as CaretStart.Choose).options.map { it.signature })
        val map = background { builder.mapFromCaret(file, text.indexOf("call"), ChangeSet(root, emptyList(), 0)) }
        // Two steps down, which is one step into Java and one inside it.
        assertEquals(setOf("nightly()", "run()", "check()"), map.model.members.map { it.signature }.toSet())
        assertEquals(text.indexOf("<fun"), background { map.locate("${box.id}#nightly()") }!!.offset)
        assertEquals("Script", background { map.sourceOf("${box.id}#nightly()") }!!.language)
        assertEquals("Java", background { map.sourceOf("shop.Pay#run()") }!!.language)
    }

    fun `test a flow crosses languages`() {
        val map = background { MapBuilder(project).mapChanges(ChangeSet(root, listOf(pay()), 0)).also { it.findFlows() } }
        val flow = map.model.flows.single { it.label == "Script: nightly" }
        assertEquals(listOf("nightly()", "run()", "check()"), flow.steps.map { it.substringAfter('#') })
    }

    fun `test a file that changed language is compared, but not judged`() {
        val moved = FileChange("jobs/daily.script.xml", "shop/Pay.java", Version.Text(before), Version.Working)
        val statuses = map(moved).members.filter { it.status != Status.EXISTING }.associate { it.signature to it.status }
        assertEquals(mapOf("run()" to Status.NEW, "check()" to Status.NEW, "nightly()" to Status.DELETED), statuses)
    }

    fun `test languages are named in a sentence`() {
        // The same order in every IDE, whichever plugin it loads first.
        assertEquals("Java, Kotlin, Groovy, JavaScript/TypeScript or Python", anyOf(languageNames() - "Script"))
        assertEquals("A, B or C", anyOf(listOf("A", "B", "C")))
    }

    private fun map(vararg changes: FileChange): MapModel = background { MapBuilder(project).mapChanges(ChangeSet(root, changes.toList(), 0)) }.model

    private fun <T> background(action: suspend () -> T): T =
        PlatformTestUtil.waitForFuture(CoroutineScope(Dispatchers.Default).async { action() }.asCompletableFuture(), 60_000)
}
