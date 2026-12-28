package dev.diffmap

import com.intellij.openapi.roots.ProjectFileIndex
import com.intellij.psi.PsiElement
import com.intellij.psi.PsiFile
import com.intellij.psi.search.GlobalSearchScope
import com.intellij.testFramework.fixtures.JavaCodeInsightFixtureTestCase
import dev.diffmap.analysis.CodeMember
import dev.diffmap.analysis.Outgoing
import dev.diffmap.analysis.languageOf
import dev.diffmap.model.Certainty

/** What Groovy calls, and what calls it, where the sample has no example of it. */
class GroovyCallsTest : JavaCodeInsightFixtureTestCase() {
    private val inProject = { element: PsiElement -> element.containingFile?.virtualFile?.let { ProjectFileIndex.getInstance(project).isInSourceContent(it) } == true }

    override fun setUp() {
        super.setUp()
        myFixture.addFileToProject("a/Port.java", "package a; public interface Port { void send(String text); }")
        myFixture.addFileToProject("a/Box.java", "package a; public class Box { private int size; public int getSize() { return size; } public void setSize(int size) { this.size = size; } public int weight() { return 1; } }")
        myFixture.addFileToProject("a/Item.groovy", "package a\nclass Item {\n String name\n int count\n Item(String name) { this.name = name }\n Item() { this('none') }\n Item plus(Item other) { other }\n}")
    }

    fun `test Java uses a Groovy property and constructor`() {
        val file = add("Use.java", "class Use { String f(Item item) { item.setName(\"x\"); return new Item(\"y\").getName(); } }")
        assertEquals(listOf("calls Item#name", "creates Item#Item(String)"), arrows(file, "f"))
        assertEquals(listOf("Item(String)", "f(Item)"), callers(member("a/Item.groovy", "name")).sorted())
    }

    fun `test a Groovy class implements a Java interface`() {
        val file = add("Mail.groovy", "class Mail implements Port {\n void send(String text) { }\n}")
        val port = member("a/Port.java", "send")
        assertEquals(listOf("a.Mail#send(String)"), languageOf(port.elements.first())!!.findImplementations(port, GlobalSearchScope.projectScope(project), 10).members.map { it.id })
        add("Caller.java", "class Caller { void go(Port port) { port.send(\"\"); } }")
        val search = languageOf(file)!!.findCallers(languageOf(file)!!.classesIn(file).single().members.single(), GlobalSearchScope.projectScope(project), 100, inProject)
        assertEquals(listOf("go(Port)"), search.callers.map { it.signature })
        assertEquals(setOf("a.Port#send(String)"), search.viaParent)
    }

    fun `test Java getters used as properties, and a value that is read and written`() {
        assertEquals(listOf("calls Box#property:size"), arrows(add("A.groovy", "class A { def f(Box box) { box.size = box.size + 1 } }"), "f"))
        assertEquals(listOf("reads Item#count", "writes Item#count"), arrows(add("B.groovy", "class B { def f(Item item) { item.count += 1 } }"), "f"))
    }

    fun `test operators and other constructors`() {
        assertEquals(listOf("calls Item#plus(Item)"), arrows(add("A.groovy", "class A { def f(Item a, Item b) { a + b } }"), "f"))
        assertEquals(listOf("calls Item#Item(String)"), arrows(myFixture.findFileInTempDir("a/Item.groovy").let { psiManager.findFile(it)!! }, "Item", 1))
    }

    fun `test conditions around a call`() {
        fun context(code: String) = outgoing(add("C${code.hashCode().toUInt()}.groovy", "class C${code.hashCode().toUInt()} { def f(Box box, n) { $code } }"), "f").edges.single().context
        assertEquals(null, context("box.weight()"))
        assertEquals("if", context("if (n) box.weight()"))
        assertEquals("if", context("n ? box.weight() : 0"))
        assertEquals("if", context("box?.weight()"))
        assertEquals("loop", context("for (i in 1..3) box.weight()"))
        assertEquals("loop", context("while (box.weight() > 2) { }"))
        assertEquals("closure", context("n.each { box.weight() }"))
        assertEquals("catch", context("try { } catch (e) { box.weight() }"))
        assertEquals(null, context("\"\${box.weight()}\""))
        assertEquals("anonymous class", context("new Object() { def x() { box.weight() } }"))
    }

    fun `test what cannot be known is counted`() {
        val found = outgoing(add("A.groovy", "class A { def f(Closure action, x, Map map) { action(1); action.call(); x.go(); x.part.name; map.key; x.class } }"), "f")
        assertEquals(listOf("action(1)", "action.call()", "x.go()", "x.part", "x.part.name").sorted(), found.unresolved.map { it.text }.sorted())
        assertEmpty(found.edges)
    }

    fun `test an untyped argument makes overloads possible, and a typed one does not`() {
        add("Over.java", "class Over { void go(long n) { } void go(String s) { } }")
        val file = add("A.groovy", "class A { def f(Over over, x) { over.go(x) }\n def g(Over over) { over.go('a') } }")
        assertEquals(listOf(Certainty.POSSIBLE, Certainty.POSSIBLE), outgoing(file, "f").edges.map { it.certainty })
        assertEquals(listOf("a.Over#go(String)" to Certainty.EXACT), outgoing(file, "g").edges.map { it.target.id to it.certainty })
    }

    fun `test every caller of a method with an optional parameter`() {
        val file = add("Opt.groovy", "class Opt { def run(int a, int b = 1) { a + b }\n def one() { run(1) }\n def two() { run(1, 2) } }")
        assertEquals(listOf("one()", "two()"), callers(languageOf(file)!!.classesIn(file).single().members.first()).sorted())
    }

    fun `test every call keeps its own place`() {
        val file = add("Twice.groovy", "class Twice { def f(n) { one(); two(); if (n) { one() } }\n def one() { }\n def two() { } }")
        val java = add("Again.java", "class Again { void f(boolean n) { one(); two(); if (n) one(); } void one() { } void two() { } }")
        val kotlin = add("Thrice.kt", "class Thrice { fun f(n: Boolean) { one(); two(); if (n) one() }\n fun one() { }\n fun two() { } }")
        for (found in listOf(outgoing(file, "f").edges, outgoing(java, "f").edges, outgoing(kotlin, "f").edges)) placesOf(found)
        // What one call may lead to shares its place.
        add("Open.java", "class Open { void go(long n) { } void go(String s) { } void stop() { } }")
        val open = outgoing(add("O.groovy", "class O { def f(Open open, x) { open.go(x); open.stop() } }"), "f").edges
        assertEquals(listOf("go 1", "go 1", "stop 2"), open.flatMap { edge -> edge.callSites.map { "${edge.target.id.substringAfter('#').substringBefore('(')} ${it.order}" } }.sorted())
    }

    private fun placesOf(found: List<dev.diffmap.analysis.OutgoingEdge>) {
        assertEquals(
            listOf("1 one", "2 two", "3 one if"),
            found.flatMap { edge -> edge.callSites.map { site -> listOfNotNull(site.order, edge.target.id.substringAfterLast('#').substringBefore('('), site.context).joinToString(" ") } }.sorted(),
        )
    }

    private fun add(name: String, code: String): PsiFile = myFixture.addFileToProject("a/$name", "package a${if (name.endsWith("java")) ";" else ""}\n$code")

    private fun find(file: PsiFile, name: String, at: Int = 0): CodeMember = languageOf(file)!!.classesIn(file).flatMap { it.members }
        .filter { it.name == name || it.id.substringAfter('#') == name }[at]
    private fun member(path: String, name: String) = find(psiManager.findFile(myFixture.findFileInTempDir(path))!!, name)
    private fun outgoing(file: PsiFile, name: String, at: Int = 0): Outgoing = find(file, name, at).let { languageOf(file)!!.outgoingFrom(it, inProject) }
    private fun arrows(file: PsiFile, name: String, at: Int = 0) =
        outgoing(file, name, at).edges.map { "${it.kind.name.lowercase()} ${it.target.id.substringAfterLast('.')}" }.sorted()
    private fun callers(member: CodeMember) =
        languageOf(member.elements.first())!!.findCallers(member, GlobalSearchScope.projectScope(project), 100, inProject).callers.map { it.signature }
}
