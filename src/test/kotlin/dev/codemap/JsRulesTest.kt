package dev.codemap

import com.intellij.testFramework.fixtures.BasePlatformTestCase
import dev.codemap.analysis.JsAnalyzer
import dev.codemap.analysis.asVersionOf
import dev.codemap.analysis.compare

/** The JavaScript and TypeScript side of the declarations, entry points and look-hard rules. No package is installed. */
class JsRulesTest : BasePlatformTestCase() {
    private val js = JsAnalyzer()

    // Declarations

    fun `test a default class goes by its own name`() {
        assertEquals(listOf("Till"), js.classesIn(parse("export default class Till { }")).map { it.name })
    }

    fun `test functions and constants`() = assertEquals(
        listOf(
            "method a(x: number, y: string)", "method b(n)", "method c()", "field d: string", "field e", "field f", "method g({ })", "method h()",
            "method top-level code", "field type T", "method default(x)",
        ).sorted(),
        members(
            """import x from "x";
               "use strict";
               export async function a(x: number, y?: string) { }
               export const b = (n) => n, c = function () { };
               let d: string, { e, f } = x;
               const g = memo(({ id }) => id);
               const h = React.memo(() => null);
               const y = require("y"), { z } = require("z");
               type T = { a: string };
               export default (x) => x;
               start();
               if (x) start();
            """,
        ).sorted(),
    )

    fun `test a value made by a call is not a function`() =
        assertEquals(listOf("field a", "field b"), members("const a = list.map((x) => x + 1);\nconst b = compute();"))

    fun `test classes`() {
        assertEquals(
            listOf("CLASS A", "INTERFACE I", "ENUM E", "CLASS B", "CLASS default", "OBJECT N", "CLASS C"),
            js.classesIn(parse("class A { }\ninterface I { a(): void }\nenum E { X }\nconst B = class { };\nexport default class { }\nnamespace N { export class C { } export function f() { } }"))
                .map { "${it.kind} ${it.name}" }.let { found -> found.sortedBy { listOf("CLASS A", "INTERFACE I", "ENUM E", "CLASS B", "CLASS default", "OBJECT N", "CLASS C").indexOf(it) } },
        )
        assertEquals(
            listOf(
                "field a: number", "field b", "method c(x)", "constructor constructor(d: string, e)", "field d: string", "method f(n: number)", "method get g()",
                "method set g(v)", "constructor static { }", "method #h()",
            ).sorted(),
            members(
                """class A { private a: number = 1; static b; c = (x) => x; constructor(private d: string, e) { }
                    f(n: string): void; f(n: number): void { } get g() { return 1 } set g(v) { } static { go() } #h() { } }""",
            ).sorted(),
        )
        assertEquals(listOf("field X", "field Y"), members("enum E { X, Y = 2 }"))
        assertEquals(listOf("field a: string", "method b(x: number)"), members("interface I { a: string; b(x: number): void }"))
    }

    fun `test old ways to export`() = assertEquals(
        listOf("method pay(n)", "method refund()", "method top-level code"),
        members("exports.pay = function (n) { };\nTill.prototype.refund = function () { };\nmodule.exports = { a: 1 };", "a.js").sorted(),
    )

    fun `test tests are rows, and only in a test`() {
        val text = """import { a } from "./a";
            describe("a", () => { beforeEach(() => a()); it("adds", () => a()); describe("when b", () => { it.each([1])("goes %s", () => { }) }) });
            test.only("alone", async () => { });"""
        assertEquals(listOf("a > beforeEach", "a > adds", "a > when b > goes %s", "alone"), rows(text, "a.test.ts"))
        assertEquals(listOf("top-level code"), rows(text, "a.ts"))
        assertEquals(listOf("top-level code", "a > adds"), rows("describe('a', () => { const x = go(); it('adds', () => { }) })", "a.spec.js"))
    }

    fun `test a changed test does not change the code around it`() {
        fun file(body: String) = js.classesIn(parse("describe('a', () => { go(); it('adds', () => { $body }) })", "a.test.js"))
        assertEquals(listOf("a > adds"), compare(file("a()"), file("b()"), js).members.map { it.member.signature })
    }

    fun `test which files`() {
        for (path in listOf("a.js", "a.mjs", "a.cjs", "a.jsx", "a.ts", "a.mts", "a.cts", "a.tsx", "minutes.js")) assertTrue(path, js.handles("src/$path"))
        for (path in listOf("a.d.ts", "a.min.js", "a-min.js", "a.generated.ts", "a.gen.ts", "a.bundle.js", "node_modules/x/a.js", "a.vue", "a.json")) assertFalse(path, js.handles("src/$path"))
        for (path in listOf("a.test.ts", "a.spec.tsx", "__tests__/a.js", "a.e2e-spec.ts")) assertTrue(path, js.isTest("src/$path"))
        for (path in listOf("contest.ts", "test.ts", "spec/a.ts")) assertFalse(path, js.isTest("src/$path"))
    }

    fun `test reformatting is not a change, and a type is`() {
        changedRows("const a = (n) => {\n  return n\n}", "const a = (n) => { return n }")
        changedRows("let a: number = 1", "let a: string = 1", "a: string")
        changedRows("export const a = 1", "const a = 1", "a")
        changedRows("function a() { return 1 }\nfunction b() { }", "function a() { return 2 }\nfunction b() { }", "a()")
    }

    // Entry points

    fun `test Express routes`() {
        val app = "import express from 'express';\nconst app = express();\nconst router = express.Router();\n"
        assertEquals(listOf("GET /a", "Any method /b", "DELETE /c/:id"), labels(app + "app.get('/a', (req, res) => { });\nrouter.all('/b', auth, (req, res) => { });\nrouter.delete('/c/:id', async (req, res) => { });").filter { !it.startsWith("Loads") })
        assertEquals(listOf("GET /a"), labels("function plain() { }\nimport { Router } from 'express';\nconst r = Router();\nr.get('/a', () => { });"))
        assertEquals(listOf("POST /a"), labels("$app app.post('/a', guard, create);\nfunction create(req, res) { }\nfunction guard(req, res) { }").filter { !it.startsWith("Loads") })
    }

    fun `test what only looks like a route`() {
        assertEmpty(labels("import axios from 'axios';\nconst api = axios.create();\nexport const a = () => api.get('/a', options);\nexport const b = () => { api.get('/a', () => { }) }"))
        assertEquals(listOf("Loads a.ts"), labels("import axios from 'axios';\nconst api = axios.create();\napi.get('/a', () => { });"))
    }

    fun `test NestJS`() {
        val nest = "import { Controller, Get, Post as Send, All } from '@nestjs/common';\nimport { Cron } from '@nestjs/schedule';\n"
        assertEquals(
            listOf("GET /orders", "GET /orders/:id", "POST /orders/a, /orders/b", "Any method /orders/c", "Scheduled: A.e()"),
            labels("$nest @Controller('orders') class A { @Get() a() { } @Get(':id') b() { } @Send(['a', 'b']) c() { } @All('c') d() { } @Cron('0') e() { } f() { } }"),
        )
        assertEquals(listOf("GET /x/a"), labels("$nest @Controller({ path: 'x' }) class A { @Get('a') a() { } }"))
        assertEmpty(labels("import { Get } from './mine';\nclass A { @Get('a') a() { } }"))
        assertEquals("Controller", js.layerOf(parse("$nest @Controller('orders') class A { }")))
        assertNull(js.layerOf(parse("class OrderService { }")))
    }

    // Look hard, in one version

    fun `test network`() {
        code("function f() { return fetch('/a') }", "Calls over HTTP")
        code("function f() { return window.fetch('/a') }", "Calls over HTTP")
        code("function f() { return new XMLHttpRequest() }", "Calls over HTTP")
        code("function f() { return axios.post('/a') }", "Calls over HTTP", imports = "import axios from 'axios';\n")
        code("function f() { return axios('/a') }", "Calls over HTTP", imports = "const axios = require('axios');\n")
        code("function f() { return get('/a') }", "Calls over HTTP", imports = "import { get } from 'node:https';\n")
        code("function f() { return http.createServer() }", imports = "import http from 'http';\n")
        code("function f(fetch) { return fetch('/a') }")
        code("function f() { return axios.post('/a') }", imports = "import axios from './axios';\n")
    }

    fun `test files, storage and processes`() {
        code("function f() { fs.readFileSync('a') }", "Uses files", imports = "import * as fs from 'node:fs';\n")
        code("function f() { readFile('a') }", "Uses files", imports = "const { readFile } = require('fs/promises');\n")
        code("function f() { localStorage.setItem('a', 'b') }", "Uses browser storage")
        code("function f() { sessionStorage.a = 'b' }", "Uses browser storage")
        code("function f(localStorage) { localStorage.get('a') }")
        code("function f() { exec('ls') }", "Starts a process", imports = "import { exec } from 'child_process';\n")
        code("function f() { /a/.exec('ls') }")
    }

    fun `test SQL`() {
        code("function f(db) { db.query('insert into orders values (1)') }", "Writes to database")
        code("function f(db, t) { db.query(`delete from \${t}`) }", "Writes to database")
        code("function f(db) { db.query('delete ' + 'from orders') }", "Writes to database")
        code("function f(db) { db.query('select * from orders') }")
    }

    fun `test hidden errors`() {
        code("function f() { try { go() } catch { } }", "Empty catch block")
        code("function f() { try { go() } catch (e) { /* fine */ } }", "Empty catch block")
        code("function f() { try { go() } catch (e) { return null } }", "Error turned into null")
        code("function f() { try { go() } catch (e) { return undefined } }", "Error turned into null")
        code("function f() { try { go() } catch (e) { stop() } }", "Exception swallowed")
        code("function f() { try { go() } catch (e) { log(e) } }")
        code("function f() { try { go() } catch (e) { throw new Error('x') } }")
        code("function f() { try { go() } catch (e) { list.map(() => { return null }); log(e) } }")
        code("function f() { go().catch(() => { }) }", "Empty catch block")
        code("function f() { go().catch(() => null) }", "Error turned into null")
        code("function f() { go().catch(() => false) }", "Exception swallowed")
        code("function f() { go().catch((e) => log(e)) }")
        code("function f() { go().catch(log) }")
        code("function f() { go().catch((e) => { throw e }) }")
    }

    // Look hard, between two versions

    fun `test removed checks`() {
        changed("function f(n) { if (!n) throw new Error(); go() }", "function f(n) { go() }", "f(n): Validation removed")
        changed("function f(n) { if (n && open) go() }", "function f(n) { if (n) go() }", "f(n): Condition removed")
        changed("function f(n) { n ? go() : stop() }", "function f(n) { go() }", "f(n): Condition removed")
        changed("function f(n) { if (n > 1) go() }", "function f(n) { if (n > 2) go() }")
        changed("function f() { go() }\nfunction g() { }", "function g() { }", "f(): Method deleted")
    }

    fun `test changed contract`() {
        changed("export function f(n) { }", "export function f(n, m) { }", "f(n, m): Public signature changed")
        changed("export const f = (n: number) => n", "export const f = (n: string) => n", "f(n: string): Public signature changed")
        changed("function f(n) { }", "function f(n, m) { }")
        changed("class A { f(n) { } }", "class A { f() { } }", "f(): Public signature changed")
        changed("class A { private f(n) { } }", "class A { private f() { } }")
        changed("class A { #f(n) { } }", "class A { #f() { } }")
        val nest = "import { Controller, Get, Post, UseGuards } from '@nestjs/common';\n"
        changed("class A { @Get('a') f() { } }", "class A { @Get('b') f() { } }", "f(): Endpoint path changed", imports = nest)
        changed("class A { @Get('a') f() { } }", "class A { @Post('a') f() { } }", "f(): Endpoint method changed", imports = nest)
        changed("class A { @UseGuards(Admin) f() { } }", "class A { f() { } }", "f(): Access rule changed", imports = nest)
        changed("@UseGuards(Admin) class A { f() { } }", "class A { f() { } }", "A: Access rule changed", imports = nest)
        val app = "import express from 'express';\nconst app = express();\n"
        changed("app.get('/a', admin, (req, res) => { go() });", "app.get('/a', (req, res) => { go() });", "GET /a: Access rule changed", imports = app)
    }

    /** The path decides whether it is a test. */
    private fun parse(text: String, path: String = "a.ts") = js.parse(project, text, path).asVersionOf("${project.basePath}/$path")
    private fun members(text: String, path: String = "a.ts") = js.classesIn(parse(text, path)).single().members.map { "${it.kind.name.lowercase()} ${it.signature}" }
    private fun rows(text: String, path: String) = js.classesIn(parse(text, path)).single().members.map { it.signature }

    private fun labels(text: String): List<String> {
        val file = myFixture.configureByText("a.ts", text)
        return js.classesIn(file).flatMap { it.members }.mapNotNull(js::entryLabel)
    }

    private fun code(function: String, vararg expected: String, imports: String = "") {
        val row = js.classesIn(myFixture.configureByText("a.ts", imports + function)).single().members.single { it.name == "f" }
        assertEquals(function, expected.toList(), js.reasonsInCode(row))
    }

    private fun changedRows(old: String, new: String, vararg expected: String) =
        assertEquals(expected.toList(), compare(js.classesIn(parse(old)), js.classesIn(parse(new)), js).members.map { it.member.signature })

    private fun changed(old: String, new: String, vararg expected: String, imports: String = "") {
        val result = compare(js.classesIn(parse(imports + old)), js.classesIn(parse(imports + new)), js)
        val actual = result.classes.flatMap { c -> c.reasons.map { "${c.name}: $it" } } + result.members.flatMap { m -> m.reasons.map { "${m.member.signature}: $it" } }
        assertEquals(new, expected.toList(), actual)
    }
}
