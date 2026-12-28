package dev.diffmap

import com.intellij.lang.javascript.psi.JSFunction
import com.intellij.lang.javascript.psi.stubs.JSImplicitElement
import com.intellij.openapi.roots.ProjectFileIndex
import com.intellij.psi.PsiElement
import com.intellij.psi.PsiFile
import com.intellij.psi.search.GlobalSearchScope
import com.intellij.psi.util.PsiTreeUtil
import com.intellij.testFramework.fixtures.BasePlatformTestCase
import dev.diffmap.analysis.CodeMember
import dev.diffmap.analysis.JsAnalyzer
import dev.diffmap.analysis.Outgoing
import dev.diffmap.analysis.behind
import dev.diffmap.model.Certainty
import java.lang.reflect.Proxy

/** What JavaScript and TypeScript call, and what calls them, where the sample has no example of it. */
class JsCallsTest : BasePlatformTestCase() {
    private val js = JsAnalyzer()
    private val inProject = { element: PsiElement -> element.containingFile?.virtualFile?.let { js.handles(it.path) && ProjectFileIndex.getInstance(project).isInContent(it) } == true }

    override fun setUp() {
        super.setUp()
        add("till.ts", "export interface Port { send(text: string): void }\nexport class Till implements Port {\n total = 0;\n constructor(private port: Port) { }\n pay(n: number) { this.total += n }\n send(text: string) { this.port.send(text) }\n get open() { return true }\n}\nexport class Plain { }\nexport function fee(n: number) { return n }\nexport const twice = (n: number) => fee(n) + fee(n);")
    }

    fun `test every way to import`() {
        assertEquals(listOf("calls fee"), arrows(add("a.ts", "import { fee as cost } from './till';\nexport function f() { cost(1) }")))
        assertEquals(listOf("calls fee"), arrows(add("b.ts", "import * as till from './till';\nexport function f() { till.fee(1) }")))
        assertEquals(listOf("calls fee"), arrows(add("c.js", "const { fee } = require('./till');\nfunction f() { fee(1) }")))
        assertEquals(listOf("calls fee"), arrows(add("d.js", "const till = require('./till');\nfunction f() { till.fee(1) }")))
        add("e.ts", "export { fee as price } from './till';\nexport { twice as default } from './till';")
        assertEquals(listOf("calls fee", "calls twice"), arrows(add("g.ts", "import double, { price } from './e';\nexport function f() { price(1); double(2) }")))
    }

    fun `test every way to import is found from the other side`() {
        add("a.ts", "import { fee as cost } from './till';\nexport function a() { cost(1) }")
        add("b.ts", "import * as till from './till';\nexport function b() { till.fee(1) }")
        add("e.ts", "export { fee as price } from './till';")
        add("g.ts", "import { price } from './e';\nexport function g() { price(1) }")
        add("own.ts", "function own() { }\nexport default own;")
        add("h.ts", "import other from './own';\nexport function h() { other() }")
        assertEquals(listOf("a()", "b()", "g()", "twice(n: number)"), callers("till.ts", "fee"))
        assertEquals(listOf("h()"), callers("own.ts", "own"))
    }

    fun `test classes`() {
        val file = add("a.ts", "import { Till, Plain } from './till';\nexport function f(till: Till) { new Till(till); new Plain(); till.pay(1); till.total++; till.open }")
        assertEquals(listOf("calls Till#get open", "calls Till#pay", "creates Till#constructor", "creates Plain", "reads Till#total", "writes Till#total").sorted(), arrows(file))
        assertEquals(listOf("f(till: Till)"), callers("till.ts", "constructor"))
        val child = add("b.ts", "import { Till } from './till';\nclass Child extends Till { constructor() { super(null); super.pay(1) } }")
        assertEquals(listOf("calls Till#constructor", "calls Till#pay"), arrows(child, "constructor"))
    }

    fun `test an interface`() {
        add("a.ts", "import { Port } from './till';\nexport function f(port: Port) { port.send('') }")
        val port = find(file("till.ts"), "send")
        assertEquals(listOf("Till#send"), js.findImplementations(port, GlobalSearchScope.projectScope(project), 10).members.map { it.id.substringAfterLast(':') })
        val search = js.findCallers(find(file("till.ts"), "send", 1), GlobalSearchScope.projectScope(project), 100, inProject)
        assertEquals(listOf("f(port: Port)", "send(text: string)"), search.callers.map { it.signature }.sorted())
        assertEquals(listOf("Port#send"), search.viaParent.map { it.substringAfterLast(':') })
    }

    fun `test a value without a type is not guessed`() {
        val file = add("a.js", "export function f(x, done) { x.pay(1); done(); x.total = 2; other(); }")
        assertEmpty(arrows(file))
        assertEquals(listOf("done()", "other()", "x.pay(1)"), outgoing(file).unresolved.map { it.text }.sorted())
        assertEmpty("The search does not guess either", callers("till.ts", "pay"))
    }

    fun `test a value that can be two things is possible`() {
        val file = add("a.ts", "class A { go() { } }\nclass B { go() { } }\nexport function f(x: A | B) { x.go() }")
        assertEquals(listOf(Certainty.POSSIBLE, Certainty.POSSIBLE), outgoing(file).edges.map { it.certainty })
        val maybe = add("b.ts", "class C { go() { } }\nclass D { go() { } }\nexport function f(x: C | D | undefined) { x?.go() }")
        assertEquals("With `?.` too", listOf(Certainty.POSSIBLE, Certainty.POSSIBLE), outgoing(maybe).edges.map { it.certainty })
        val overloaded = add("c.ts", "class E { go(a: string): void; go(a: number): void; go(a: any) { } }\nexport function f(x: E) { x.go(1) }")
        assertEquals("One method with several signatures is one method", listOf(Certainty.EXACT), outgoing(overloaded).edges.map { it.certainty })
    }

    fun `test a getter and a setter of one name`() {
        val file = add("a.ts", "class G { get size() { return 1 }\n set size(n: number) { } }\nexport function read(x: G) { return x.size }\nexport function write(x: G) { x.size = 2 }\nexport function both(x: G) { x.size += 2 }")
        assertEquals(listOf("calls G#get size"), arrows(file, "read"))
        assertEquals(listOf("calls G#set size"), arrows(file, "write"))
        assertEquals(listOf("calls G#get size", "calls G#set size"), arrows(file, "both"))
        for (name in listOf("read", "write", "both")) assertEquals(name, setOf(Certainty.EXACT), outgoing(file, name).edges.map { it.certainty }.toSet())
    }

    /** The IDE's TypeScript service does not run in tests. In the IDE, it answers with a stand-in that points at the declaration. */
    fun `test the TypeScript service's stand-in for a method leads to the method`() {
        val method = PsiTreeUtil.findChildrenOfType(file("till.ts"), JSFunction::class.java).first { it.name == "pay" }
        val standIn = Proxy.newProxyInstance(javaClass.classLoader, arrayOf(JSImplicitElement::class.java)) { self, called, given ->
            when (called.name) {
                "getNavigationElement" -> method
                "equals" -> self === given[0]
                "hashCode" -> 1
                else -> null
            }
        } as JSImplicitElement
        assertEquals(listOf<PsiElement>(method), behind(standIn))
    }

    fun `test functions inside a function and in an object`() {
        val file = add("a.ts", "import { fee } from './till';\nexport function f() { const inner = () => fee(1); function deep() { }\n inner(); deep(); api.load() }\nconst api = { load() { fee(2) } };")
        assertEquals(listOf("calls api", "calls fee", "reads api"), arrows(file))
        assertEmpty(outgoing(file).unresolved)
        assertEquals(listOf("calls fee"), arrows(file, "api"))
    }

    fun `test packages that are not installed`() {
        val file = add("a.tsx", "import React, { useState } from 'react';\nimport Box from 'boxes';\nexport function f() { const [n, setN] = useState(0); setN(1); React.useEffect(() => { }); process.exit(1); return <Box><Own/><p/></Box> }\nconst Own = () => null;")
        assertEquals(listOf("calls Own"), arrows(file))
        assertEmpty(outgoing(file).unresolved)
        assertEquals(listOf("<Box>", "React.useEffect", "process.exit", "setN", "useState"), outgoing(file).libraryCalls.sorted())
    }

    fun `test conditions around a call`() {
        var n = 0
        fun context(code: String) = outgoing(add("c${n++}.ts", "import { fee, Till } from './till';\nexport async function f(x: any, t: Till) { $code }")).edges.filter { it.kind.name == "CALLS" }.single().context
        assertEquals(null, context("fee(1)"))
        assertEquals(null, context("await fee(1)"))
        assertEquals("if", context("if (x) fee(1)"))
        assertEquals(null, context("if (fee(1)) { }"))
        assertEquals("if", context("x ? fee(1) : 0"))
        assertEquals("if", context("x && fee(1)"))
        assertEquals("if", context("t?.pay(1)"))
        assertEquals("loop", context("for (const i of x) fee(i)"))
        assertEquals("loop", context("while (fee(1)) { }"))
        assertEquals("switch", context("switch (x) { case 1: fee(1) }"))
        assertEquals("catch", context("try { } catch (e) { fee(1) }"))
        assertEquals("callback", context("x.map(() => fee(1))"))
        assertEquals(null, context("(() => fee(1))()"))
        assertEquals("method reference", context("x.map(fee)"))
    }

    fun `test a route, a wrapped component and recursion`() {
        assertEquals(listOf("calls fee", "calls guard", "reads app"), arrows(add("a.ts", "import express from 'express';\nimport { fee } from './till';\nconst app = express();\nconst guard = (req, res) => { };\napp.get('/a', guard, (req, res) => fee(1));"), "GET /a"))
        assertEquals(null, outgoing(add("b.ts", "import { fee } from './till';\nexport const f = memo(() => fee(1));")).edges.single().context)
        assertEquals(listOf("calls f"), arrows(add("d.ts", "export const f = (n) => n ? f(n - 1) : 0;")))
    }

    fun `test old modules`() {
        add("old.js", "exports.pay = function (n) { };\nfunction refund() { }\nmodule.exports.refund = refund;")
        assertEquals(listOf("calls pay", "calls refund"), arrows(add("a.js", "const old = require('./old');\nfunction f() { old.pay(1); old.refund() }")))
    }

    fun `test every call keeps its own place`() {
        val found = outgoing(add("twice.ts", "function one() { }\nfunction two() { }\nexport function f(n: boolean) { one(); two(); if (n) one() }")).edges
        assertEquals(
            listOf("1 one", "2 two", "3 one if"),
            found.flatMap { edge -> edge.callSites.map { site -> listOfNotNull(site.order, edge.target.id.substringAfterLast('#').substringBefore('('), site.context).joinToString(" ") } }.sorted(),
        )
    }

    private fun add(name: String, code: String): PsiFile = myFixture.addFileToProject(name, code)
    private fun file(name: String) = psiManager.findFile(myFixture.findFileInTempDir(name))!!
    private fun find(file: PsiFile, name: String, at: Int = 0): CodeMember = js.classesIn(file).flatMap { it.members }.filter { it.name == name }.sortedBy { it.elements.first().textOffset }[at]
    private fun outgoing(file: PsiFile, name: String = "f"): Outgoing = js.outgoingFrom(find(file, name), inProject)
    private fun arrows(file: PsiFile, name: String = "f") = outgoing(file, name).edges.map { "${it.kind.name.lowercase()} ${it.target.id.substringAfterLast(':').substringAfter("ts#").substringAfter("tsx#").substringAfter("js#").substringAfter("x#")}" }.sorted()
    private fun callers(file: String, name: String) = js.findCallers(find(file(file), name), GlobalSearchScope.projectScope(project), 100, inProject).callers.map { it.signature }.sorted()
}
