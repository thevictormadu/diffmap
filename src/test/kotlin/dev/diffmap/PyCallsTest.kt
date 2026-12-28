package dev.diffmap

import com.intellij.openapi.roots.ProjectFileIndex
import com.intellij.psi.PsiElement
import com.intellij.psi.PsiFile
import com.intellij.psi.search.GlobalSearchScope
import com.intellij.testFramework.fixtures.BasePlatformTestCase
import dev.diffmap.analysis.CodeMember
import dev.diffmap.analysis.Outgoing
import dev.diffmap.analysis.PyAnalyzer
import dev.diffmap.model.Certainty

/** What Python calls, and what calls it, where the sample has no example of it. There is no interpreter, and no package is installed. */
class PyCallsTest : BasePlatformTestCase() {
    private val py = PyAnalyzer()
    private val inProject = { element: PsiElement -> element.containingFile?.virtualFile?.let { py.handles(it.path) && ProjectFileIndex.getInstance(project).isInContent(it) } == true }

    override fun setUp() {
        super.setUp()
        add(
            "till.py",
            """
            class Port:
                def send(self, text): raise NotImplementedError
            class Till(Port):
                total: int = 0
                def __init__(self, port: Port): self.port = port
                def pay(self, n): self.total += n
                def send(self, text): self.port.send(text)
                @property
                def open(self): return True
                @open.setter
                def open(self, value): pass
                @classmethod
                def make(cls): return cls(Port())
                @staticmethod
                def help(): pass
            class Plain: pass
            class Child(Till): pass
            def fee(n): return n
            twice = lambda n: fee(n) + fee(n)
            def logged(f): return f
            """.trimIndent(),
        )
    }

    fun `test every way to import`() {
        assertEquals(listOf("calls fee"), arrows(add("a.py", "from till import fee as cost\ndef f(): cost(1)")))
        assertEquals(listOf("calls fee"), arrows(add("b.py", "import till\ndef f(): till.fee(1)")))
        assertEquals(listOf("calls fee"), arrows(add("c.py", "import till as t\ndef f(): t.fee(1)")))
        assertEquals(listOf("calls fee", "calls twice"), arrows(add("d.py", "from till import *\ndef f(): twice(fee(1))")))
        assertEquals(listOf("calls fee"), arrows(add("e.py", "def f():\n    from till import fee\n    fee(1)")))
        add("shop/__init__.py", "from till import fee as price")
        assertEquals(listOf("calls fee"), arrows(add("g.py", "from shop import price\ndef f(): price(1)")))
        assertEquals(listOf("calls fee"), arrows(add("shop/h.py", "from . import price\ndef f(): price(1)")))
    }

    fun `test every way to import is found from the other side`() {
        add("a.py", "from till import fee as cost\ndef a(): cost(1)")
        add("b.py", "import till\ndef b(): till.fee(1)")
        add("shop/__init__.py", "from till import fee as price")
        add("g.py", "from shop import price\ndef g(): price(1)")
        add("h.py", "from till import *\ndef h(): fee(1)")
        add("same.py", "def fee(n): pass\ndef own(): fee(1)")
        assertEquals(listOf("a()", "b()", "g()", "h()", "twice(n)"), callers("till.py", "fee"))
    }

    fun `test classes`() {
        val file = add("a.py", "from till import Till, Plain\ndef f(till: Till):\n    Till(till)\n    Plain()\n    till.pay(1)\n    till.total += 1\n    till.open\n    till.open = 2\n    Till.help()")
        assertEquals(
            listOf("calls Till#open", "calls Till#open.setter", "calls Till#pay", "calls Till#help", "creates Till#__init__", "creates Plain", "reads Till#total", "writes Till#total").sorted(), arrows(file),
        )
        assertEquals(listOf("f(till: Till)", "make()"), callers("till.py", "__init__"))
        assertEquals(listOf("creates Till#__init__", "creates Port").sorted(), arrows(file("till.py"), "make"))
        val child = add("b.py", "from till import Till\nclass C(Till):\n    def __init__(self):\n        super().__init__(None)\n        super().pay(1)")
        assertEquals(listOf("calls Till#__init__", "calls Till#pay"), arrows(child, "__init__"))
        assertEquals(listOf("C#__init__", "Till#make", "a.py#f"), callerIds("till.py", "__init__"))
    }

    fun `test a class without a constructor of its own runs its parent's`() {
        assertEquals(listOf("calls Till#__init__", "creates Child"), arrows(add("a.py", "from till import Child\ndef f(): Child(None)")))
        assertEquals(listOf("f()", "make()"), callers("till.py", "__init__"))
    }

    fun `test a method that is overridden`() {
        add("a.py", "from till import Port\ndef f(port: Port): port.send('')")
        val scope = GlobalSearchScope.projectScope(project)
        assertEquals(listOf("Till#send"), py.findImplementations(find(file("till.py"), "send"), scope, 10).members.map { it.id.substringAfterLast(':') })
        val search = py.findCallers(find(file("till.py"), "send", 1), scope, 100, inProject)
        assertEquals(listOf("f(port: Port)", "send(text)"), search.callers.map { it.signature }.sorted())
        assertEquals(1, search.viaParent.size)
    }

    fun `test a value that can be one of several`() {
        val edges = outgoing(add("a.py", "from till import Till\nclass Box:\n    def pay(self, n): pass\ndef f(x: Till | Box): x.pay(1)")).edges
        assertEquals(listOf("Box#pay", "Till#pay"), edges.map { it.target.id.substringAfterLast(':') }.sorted())
        assertEquals(setOf(Certainty.POSSIBLE), edges.map { it.certainty }.toSet())
    }

    fun `test nothing is guessed for a value without a type`() {
        val found = outgoing(add("a.py", "def f(till, work):\n    till.pay(1)\n    work()\n    till.port.send(1)\n    [x.pay() for x in till]"))
        assertEquals(emptyList<String>(), found.edges.map { it.target.id })
        assertEquals(listOf("till.pay(1)", "work()", "till.port.send(1)", "x.pay()"), found.unresolved.map { it.text })
        assertEquals(emptyList<String>(), found.libraryCalls)
        assertEquals(emptyList<String>(), callers("till.py", "pay"))
    }

    fun `test calls to Python and to packages are not unresolved`() {
        val found = outgoing(
            add(
                "a.py",
                """
                import json, numpy as np
                from flask import Flask, request
                app = Flask(__name__)
                def f(names: list[str], text: str, n: int | None = None):
                    json.dumps(len(names))
                    np.zeros(3).sum()
                    request.args.get("a")
                    app.logger.info("x")
                    names.append("a")
                    text.strip().lower()
                    "a,b".split(",")
                    ", ".join(names)
                    with open("x") as file: file.read()
                    found = {}
                    found.get("a")
                    raise ValueError("x")
                """.trimIndent(),
            ),
        )
        assertEquals(emptyList<String>(), found.unresolved.map { it.text })
        assertEquals(
            listOf("len", "json.dumps", "np.zeros", "np.zeros.sum", "request.args.get", "app.logger.info", "names.append", "text.strip", "text.strip.lower", "split", "join", "open", "file.read", "found.get", "ValueError"),
            found.libraryCalls,
        )
    }

    fun `test what a list holds is not Python's`() {
        val found = outgoing(add("a.py", "from db import session\nfrom till import Till\ndef f(all: list, one: dict):\n    all[0].pay()\n    one.get('a').pay()\n    session.get(Till, 1).pay()"))
        assertEquals(listOf("all[0].pay()", "one.get('a').pay()", "session.get(Till, 1).pay()"), found.unresolved.map { it.text })
    }

    fun `test what a Django model finds is ours`() {
        val found = outgoing(add("a.py", "from django.db import models\nclass Order(models.Model):\n    def close(self): pass\ndef f():\n    Order.objects.get(id=1).close()"))
        assertEquals(listOf("Order.objects.get"), found.libraryCalls)
        assertEquals(listOf("Order.objects.get(id=1).close()"), found.unresolved.map { it.text })
    }

    fun `test functions that are handed over`() {
        val found = outgoing(add("a.py", "from till import fee, logged\ndef f(x):\n    run = fee\n    run(1)\n    x.each(fee)\n    x.each(lambda n: fee(n))"))
        // Taken as a value twice, and called through a name and in the lambda.
        assertEquals(listOf("calls fee, lines 3, 4, 5, 6"), found.edges.map { edge -> "calls ${edge.target.id.substringAfterLast('#')}, lines ${edge.callSites.joinToString { it.line.toString() }}" })
        assertEquals(listOf("x.each(fee)", "x.each(lambda n: fee(n))"), found.unresolved.map { it.text })
    }

    fun `test decorators`() {
        val file = add("a.py", "from functools import cache\nfrom till import logged\n@cache\n@logged\ndef f(): pass")
        assertEquals(listOf("calls logged, decorator"), outgoing(file).edges.map { "calls ${it.target.id.substringAfterLast('#')}, ${it.context}" })
        assertEquals(listOf("f()"), callers("till.py", "logged"))
    }

    fun `test the condition around a call`() {
        fun around(code: String) = outgoing(add("a${count++}.py", "from till import fee\ndef f(x):\n" + code.prependIndent("    "))).edges.single().context
        assertNull(around("if fee(1): pass"))
        assertNull(around("for a in fee(1): pass"))
        assertNull(around("[a for a in fee(1)]"))
        assertNull(around("try:\n    fee(1)\nfinally:\n    pass"))
        assertNull(around("with fee(1): pass"))
        assertNull(around("(lambda: fee(1))()"))
        for (code in listOf("if x: fee(1)", "if x: pass\nelse: fee(1)", "if x: pass\nelif x > 1: fee(1)", "a = fee(1) if x else 2", "x and fee(1)")) assertEquals(code, "if", around(code))
        for (code in listOf("for a in x: fee(1)", "while x: fee(1)", "[fee(a) for a in x]")) assertEquals(code, "loop", around(code))
        assertEquals("catch", around("try: pass\nexcept ValueError: fee(1)"))
        assertEquals("switch", around("match x:\n    case 1: fee(1)"))
        assertEquals("callback", around("def later(): fee(1)\nx.run(later)"))
        assertEquals("callback", around("x.run(lambda: fee(1))"))
    }

    fun `test types are not calls`() {
        assertEquals(emptyList<String>(), arrows(add("a.py", "from till import Till\ndef f(till: Till) -> Till:\n    other: Till | None = None\n    return other")))
        assertEquals(listOf("creates Plain"), arrows(add("b.py", "from till import Plain\ndef f(): raise Plain")))
    }

    fun `test constants and attributes`() {
        add("a.py", "RATE = 2\ndef read(): return RATE\ndef write():\n    global RATE\n    RATE = 3\ndef own():\n    RATE = 4\n    return RATE")
        assertEquals(listOf("read()", "write()"), callers("a.py", "RATE"))
        assertEquals(listOf("send(text)"), callers("till.py", "port").filter { it != "__init__(port: Port)" })
    }

    // The IDE looks through many files on several threads at once.
    fun `test no caller is lost among many files`() {
        for (n in 1..60) add("many/m$n.py", "from till import fee\n" + (1..3).joinToString("\n") { "def f${n}_$it(): fee($it)" })
        val expected = (1..60).flatMap { n -> (1..3).map { "f${n}_$it()" } } + "twice(n)"
        repeat(20) { assertEquals(expected.sorted(), callers("till.py", "fee", limit = 500)) }
    }

    private var count = 0
    fun `test every call keeps its own place`() {
        val found = outgoing(add("twice.py", "def one(): pass\ndef two(): pass\ndef f(n):\n    one()\n    two()\n    if n:\n        one()")).edges
        assertEquals(
            listOf("1 one", "2 two", "3 one if"),
            found.flatMap { edge -> edge.callSites.map { site -> listOfNotNull(site.order, edge.target.id.substringAfterLast('#').substringBefore('('), site.context).joinToString(" ") } }.sorted(),
        )
    }

    private fun add(name: String, code: String): PsiFile = myFixture.addFileToProject(name, code)
    private fun file(name: String) = psiManager.findFile(myFixture.findFileInTempDir(name))!!
    private fun find(file: PsiFile, name: String, at: Int = 0): CodeMember =
        py.classesIn(file).flatMap { it.members }.filter { it.id.substringAfterLast('#') == name }.sortedBy { it.elements.first().textOffset }[at]
    private fun outgoing(file: PsiFile, name: String = "f"): Outgoing = py.outgoingFrom(find(file, name), inProject)
    private fun arrows(file: PsiFile, name: String = "f") = outgoing(file, name).edges.map { "${it.kind.name.lowercase()} ${it.target.id.substringAfterLast(':').substringAfter("py#")}" }.sorted()
    private fun search(file: String, name: String, limit: Int = 100) = py.findCallers(find(file(file), name), GlobalSearchScope.projectScope(project), limit, inProject).callers
    private fun callers(file: String, name: String, limit: Int = 100) = search(file, name, limit).map { it.signature }.sorted()
    private fun callerIds(file: String, name: String) = search(file, name).map { it.id.substringAfterLast(':').substringAfterLast('/') }.sorted()
}
