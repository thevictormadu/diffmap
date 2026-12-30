package dev.diffmap.explain

import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class ExplainTest {
    @get:Rule val folder = TemporaryFolder()

    private fun source(id: String, path: String = "src/A.java", code: String = "void f() { }", calls: List<Called> = emptyList()) =
        MethodSource(id, path, "h-$id", code, calls)

    // Excluded files

    @Test fun `exclude patterns`() {
        fun excluded(pattern: String, path: String) = Excludes(pattern).matches(path)
        assertTrue(excluded("*Secret*.java", "src/a/MySecretStore.java"))
        assertTrue(excluded("/src/vault/**", "src/vault/deep/A.java"))
        assertTrue(excluded("vault/", "src/vault/A.java"))
        assertTrue(excluded("src/vault", "src/vault/A.java"))
        assertTrue(excluded("**/vault/*.java", "vault/A.java"))
        assertFalse(excluded("/vault/**", "src/vault/A.java"))
        assertFalse(excluded("*.kt", "src/A.java"))
        assertFalse(excluded("", "src/A.java"))
        assertTrue("Every line counts and comments do not", Excludes("# mine\n\n*.kt\nvault/").matches("vault/A.java"))
    }

    @Test fun `nothing about an excluded file is sent`() {
        val flow = FlowSource("flow:x", "GET /x", "h", listOf(Called("A.f()", "src/A.java"), Called("Vault.open()", "src/vault/Vault.java")))
        val prepared = prepare(
            listOf(source("A#f()", calls = listOf(Called("Vault.open()", "src/vault/Vault.java"), Called("B.g()", "src/B.java"))), source("Vault#open()", "src/vault/Vault.java")),
            flow, Excludes("vault/"),
        )
        val prompt = prepared.batches.single().prompt
        assertFalse(prompt, "Vault" in prompt)
        assertTrue("B.g()" in prompt)
        assertEquals(listOf("Vault#open()"), prepared.skipped.map { it.id })
    }

    @Test fun `a connection is asked about with its caller's code`() {
        fun connection(to: String, path: String) = ConnectionSource("A#f() -> $to", path, "h1 h2", "A.f() calls $to, inside if")
        val caller = MethodSource("A#f()", "src/A.java", "h1", "void f() { g(); }", emptyList(), explain = false, listOf(connection("B#g()", "src/B.java"), connection("Vault#open()", "src/vault/Vault.java")))
        val prepared = prepare(listOf(caller, source("C#read()").let { MethodSource(it.id, it.path, it.hash, it.code, it.calls, explain = false) }), null, Excludes("vault/"))
        val batch = prepared.batches.single()
        assertEquals(mapOf("A#f() -> B#g()" to "h1 h2"), batch.hashes)
        assertTrue(batch.prompt, "### Code to read, not to explain: A#f()\nvoid f() { g(); }" in batch.prompt)
        assertFalse(batch.prompt, "Vault" in batch.prompt)
        assertFalse("Code nothing needs is not sent", "C#read()" in batch.prompt)
        assertEquals(listOf("A#f() -> Vault#open()"), prepared.skipped.map { it.id })
        assertNull("An arrow that is not on the map", readReply("{\"explanations\":[{\"id\":\"A#f() -> Made#up()\",\"summary\":\"x\"}]}", batch.hashes.keys))
    }

    // Secrets

    @Test fun `obvious secrets are masked`() {
        val secrets = listOf(
            """String password = "hunter2";""" to "hunter2",
            """config.setApiKey("abc-def");""" to "abc-def",
            """map.put("client_secret", "s3cr3t!");""" to "s3cr3t!",
            """String url = "jdbc:postgres://bob:pa55@db/x";""" to "pa55",
            """var a = "AKIAIOSFODNN7EXAMPLE";""" to "AKIAIOSFODNN7EXAMPLE",
            """var a = "ghp_abcdefghijklmnopqrstuvwxyz0123456789";""" to "ghp_abc",
            """var a = "eyJhbGciOiJIUzI1NiJ9.eyJzdWIiOiIxIn0.abcdefghijk";""" to "eyJhbGci",
            "var token = \"\"\"\n  many\n  lines\n  \"\"\";" to "many",
            """header("Authorization", "Bearer abc.def.ghi");""" to "abc.def",
            """var a = "9f86d081884c7d659a2feaa0c55ad015a3bf4f1b";""" to "9f86d081",
        )
        for ((code, secret) in secrets) {
            val masked = mask(code)
            assertFalse("$code became ${masked.text}", secret in masked.text)
            assertEquals(code, 1, masked.count)
        }
    }

    @Test fun `a very long text is masked too`() {
        for (long in listOf("x".repeat(19_000), "\\n".repeat(9_000))) {
            val masked = mask("String token = \"$long\"; int kept = 1;")
            assertEquals("String token = \"***\"; int kept = 1;", masked.text)
            assertEquals(1, masked.count)
        }
    }

    @Test fun `ordinary code is left alone`() {
        for (code in listOf(
            """if (request.lines().isEmpty()) throw new IllegalArgumentException("An order needs at least one line");""",
            """jdbc.update("insert into orders(customer, total) values (?, ?)", a, b);""", """token.isValid();""",
            """URI.create("https://pay.example/" + type);""", """boolean ok = password.equals(other);""",
        )) assertEquals(code, mask(code).text)
    }

    @Test fun `the preview counts what was masked`() {
        val prepared = prepare(listOf(source("A#f()", code = """String password = "hunter2";""")), null, Excludes(""))
        assertEquals(1, prepared.masked)
        assertFalse("hunter2" in prepared.batches.single().prompt)
    }

    // Size

    @Test fun `many methods are split and a huge one is left out`() {
        val prepared = prepare((1..40).map { source("A#f$it()") } + source("A#huge()", code = "x".repeat(200_000)), null, Excludes(""))
        assertEquals(40, prepared.batches.sumOf { it.hashes.size })
        assertTrue(prepared.batches.size > 1)
        assertEquals(listOf("A#huge()"), prepared.skipped.map { it.id })
    }

    // Replies

    @Test fun `a reply is found inside other text`() {
        val reply = readReply("Sure!\n```json\n{\"explanations\":[{\"id\":\"a\",\"summary\":\" Adds\\nup. \",\"extra\":1}]}\n```", setOf("a"))!!
        assertEquals(Answer("a", "Adds up.", null), reply.accepted.single())
    }

    @Test fun `replies in the wrong shape are refused`() {
        for (text in listOf("", "hello", "[]", "{}", "{\"explanations\":{}}", "{\"explanations\":[{\"id\":\"a\"}]}", "{\"explanations\":[{\"id\":\"b\",\"summary\":\"x\"}]}")) {
            assertNull(text, readReply(text, setOf("a")))
        }
    }

    @Test fun `a very long answer is cut`() {
        val reply = readReply("{\"explanations\":[{\"id\":\"a\",\"summary\":\"${"word ".repeat(500)}\"}]}", setOf("a"))!!
        assertTrue(reply.accepted.single().summary.length <= 300)
    }

    // Consent

    @Test fun `another tool, program or argument needs its own consent`() {
        fun connection(id: String, path: String, vararg arguments: String) = Connection(object : ExplanationProvider by FakeProvider("good", mutableListOf()) {
            override val id = id
        }, Tool(path, arguments.toList()))
        val given = connection("a", "/bin/a", "x").recipient
        for (other in listOf(connection("b", "/bin/a", "x"), connection("a", "/bin/b", "x"), connection("a", "/bin/a", "y"), connection("a", "/bin/a"))) {
            assertFalse(given == other.recipient)
        }
    }

    // Cache

    @Test fun `an explanation is kept and goes out of date with the code`() {
        val file = folder.root.toPath().resolve("cache/x.json")
        val store = ExplanationStore(file)
        assertNull(store.find("a", "h1"))
        store.add(mapOf("a" to Explanation("h1", "Fake", "Adds.", null)))
        assertFalse(store.find("a", "h1")!!.outOfDate)
        val again = ExplanationStore(file)
        assertEquals("Fake", again.find("a", "h1")!!.explanation.provider)
        assertTrue(again.find("a", "h2")!!.outOfDate)
        again.clear()
        assertNull(ExplanationStore(file).find("a", "h1"))
    }

    @Test fun `a damaged cache is started again`() {
        val file = folder.newFile("x.json").toPath()
        file.toFile().writeText("{ nonsense")
        assertNull(ExplanationStore(file).find("a", "h"))
    }

    @Test fun `nothing left to send is a clear error`() {
        val error = assertThrows(ExplanationException::class.java) {
            runBlocking {
                Explainer(TestConsent()) { true }.explain(Connection(FakeProvider("good", mutableListOf()), Tool("x")), prepare(listOf(source("A#f()")), null, Excludes("*.java"))) { }
            }
        }
        assertTrue(error.message!!.contains("exclude"))
    }

    // Comparing with a task

    private fun changed(path: String, lines: String, vararg ids: String) = ChangedFile(path, "changed", lines, countMasks(lines), ids.associateWith { "changed" })

    @Test fun `a comparison leaves out excluded files, secrets and what does not fit`() {
        val asked = prepareComparison(
            "Use token = \"abc123\" for the call", listOf(changed("src/A.java", "+int a;", "A#a"), changed("vault/V.java", "+int v;", "V#v"), changed("src/Big.java", "x".repeat(200_000), "Big#b")), Excludes("vault/"),
        )
        assertFalse(asked.prompt, "abc123" in asked.prompt || "V#v" in asked.prompt || "Big" in asked.prompt)
        assertEquals(setOf("A#a"), asked.ids)
        assertTrue("An id has a line of its own, so it is copied without anything else", "id: A#a" in asked.prompt.lines())
        assertEquals(1, asked.masked)
        assertEquals(listOf("vault/V.java" to "matches the exclude list", "src/Big.java" to "too much to send at once"), asked.skipped.map { it.id to it.reason })
    }

    @Test fun `a file moved out of an excluded folder is not sent, because its old lines were excluded`() {
        val moved = ChangedFile("src/V.java", "changed", "-int secretRule;", 0, mapOf("V#v" to "changed"), oldPath = "vault/V.java")
        val asked = prepareComparison("Move it", listOf(moved), Excludes("vault/"))
        assertFalse(asked.prompt, "secretRule" in asked.prompt)
        assertEquals(listOf("src/V.java"), asked.skipped.map { it.id })
    }

    @Test fun `a comparison only asks questions, and only quotes what the task says`() {
        val asked = prepareComparison("Add a limit of\n5 orders per day.", listOf(changed("src/A.java", "+int a;", "A#a")), Excludes(""))
        fun read(missing: String, extra: String) = readComparison("Sure: {\"askedNotFound\":[$missing],\"foundNotAsked\":[$extra]}", asked, "Fake")!!
        val compared = read("""{"quote":"Limit of 5 orders","question":"Is there a limit?"},{"quote":"Send an email","question":"The email is missing."}""", """{"id":"A#a","question":"What is a for?"},{"id":"B#b","question":"And b?"}""")
        assertEquals(listOf(Missing("Limit of 5 orders", "Is there a limit?"), Missing(null, "To check: The email is missing.")), compared.askedNotFound)
        assertEquals(listOf(Unasked("A#a", "What is a for?")), compared.foundNotAsked)
        assertEquals(1, compared.rejected)
        assertTrue(read("", "").run { askedNotFound.isEmpty() && foundNotAsked.isEmpty() })
        assertNull("Both lists are needed", readComparison("{\"askedNotFound\":[]}", asked, "Fake"))
        assertNull(readComparison("No idea", asked, "Fake"))
    }

    // Summaries

    @Test fun `a summary leaves out excluded files and secrets, and says how many commits it does not list`() {
        val files = listOf(changed("src/A.java", "+int a;", "A#a"), changed("vault/V.java", "+int v;", "V#v"))
        val asked = prepareSummary(files, (1..101).map { "Step $it" } + "Use token = \"abc123\"", Excludes("vault/"))
        assertFalse(asked.prompt, "abc123" in asked.prompt || "V#v" in asked.prompt)
        assertEquals(setOf("A#a"), asked.ids)
        assertEquals(1, asked.masked)
        assertEquals(listOf("vault/V.java"), asked.skipped.map { it.id })
        assertFalse("- Step 2" in asked.prompt.lines())
        assertTrue("- Step 3" in asked.prompt.lines() && "(2 earlier ones left out)" in asked.prompt.lines())
        assertFalse("Commit messages, oldest" in prepareSummary(files, emptyList(), Excludes("")).prompt)
    }

    @Test fun `a summary only keeps ids that are in the change`() {
        fun read(items: String, overview: String = "All.") = readSummary("Sure: {\"overview\":\"$overview\",\"items\":[$items]}", setOf("a", "b"))
        val said = read("""{"text":"One.","ids":["a","x","a"]},{"text":"Made up.","ids":["y"]},{"text":"Imports.","ids":[]},{"text":" ","ids":["b"]}""")!!
        assertEquals(listOf("One." to listOf("a"), "Imports." to emptyList()), said.items.map { it.text to it.ids })
        assertEquals(2, said.rejected)
        assertNull("It has to say something", read("", overview = " "))
        for (text in listOf("No idea", "{}", "{\"overview\":\"x\"}")) assertNull(text, readSummary(text, setOf("a")))
    }

    @Test fun `summaries are kept for each choice of changes`() {
        val file = folder.root.toPath().resolve("cache/s.json")
        fun summary(text: String) = Summary("h", "Fake", text, listOf(SummaryItem("One.", listOf("a"))), mapOf("a" to "A.a()"), null)
        SummaryStore(file).apply { add("staged", summary("S")); add("uncommitted", summary("U")) }
        val again = SummaryStore(file)
        assertEquals(listOf("S", "U", null), listOf("staged", "uncommitted", "branch").map { again.find(it)?.overview })
        assertEquals("A.a()", again.find("staged")!!.names["a"])
        again.clear()
        assertNull(SummaryStore(file).find("staged"))
        file.toFile().writeText("{ nonsense")
        assertNull(SummaryStore(file).find("staged"))
    }
}
