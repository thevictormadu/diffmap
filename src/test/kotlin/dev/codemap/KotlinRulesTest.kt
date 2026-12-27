package dev.codemap

import com.intellij.testFramework.fixtures.BasePlatformTestCase
import dev.codemap.analysis.KotlinAnalyzer
import dev.codemap.analysis.compare
import dev.codemap.model.ClassKind
import dev.codemap.model.MemberKind

/** The Kotlin side of the declarations, entry points and look-hard rules. Neither Spring nor Kotlin's library is there. */
class KotlinRulesTest : BasePlatformTestCase() {
    private val kotlin = KotlinAnalyzer()

    // Declarations

    fun `test members`() {
        assertEquals(
            listOf(
                "constructor A(Int, String)", "field a: Int", "property b (get, set)", "field c: Int", "property d (get)", "property e (get)", "method f",
                "method g(vararg String)", "method List<T>.h()", "constructor A(Int)", "constructor init { }",
            ).sorted(),
            members(
                """class A(private val a: Int, var b: String) { private val c: Int = 1; val d by lazy { 2 }; var e = 3
                    private set
                    val f get() = 4
                    fun g(vararg s: String) { fun inner() { } }
                    fun <T> List<T>.h() { }
                    constructor(n: Int) : this(n, "")
                    init { println(1) }
                    init { println(2) }
                }""",
            ).sorted(),
        )
    }

    fun `test classes`() = assertEquals(
        listOf("FILE Version.kt", "INTERFACE I", "OBJECT O", "CLASS A", "OBJECT Companion", "CLASS N", "ENUM E", "CLASS D").sorted(),
        kotlin.classesIn(parse("interface I; object O; class A { companion object { fun x() { } }\n class N }\n enum class E { X { fun y() { } } }\n data class D(val n: Int)\n fun top() { class Local }"))
            .map { "${it.kind} ${it.name}" }.map { if (it.startsWith("FILE")) "FILE Version.kt" else it }.sorted(),
    )

    fun `test a script is not mapped`() {
        assertTrue(kotlin.handles("a/B.kt"))
        assertFalse(kotlin.handles("build.gradle.kts"))
    }

    // Entry points

    fun `test entry points`() {
        entry("@PostMapping fun f() { }", "POST /orders", on = "@RequestMapping(\"/orders\")")
        entry("@GetMapping(\"/{id}\") fun f() { }", "GET /orders/{id}", on = "@RequestMapping(path = [\"orders/\"])")
        entry("@RequestMapping(\"/x\", method = [RequestMethod.PUT]) fun f() { }", "PUT /x")
        entry("@GetMapping(\"/a\", \"/b\") fun f() { }", "GET /a, /b")
        entry("@Scheduled(cron = \"0\") fun f() { }", "Scheduled: A.f()")
        entry("@EventListener fun f(s: String) { }", "Event: A.f()")
        entry("@KafkaListener(topics = [\"t\"]) fun f(s: String) { }", "Message: A.f()")
        entry("fun f() { }", null)
        entry("fun main(args: Array<String>) { }", null)
        entry("@GetMapping fun f() { }", null, imports = "import my.own.GetMapping\n")
    }

    fun `test main`() {
        fun label(text: String) = kotlin.classesIn(parse(text)).flatMap { it.members }.firstNotNullOfOrNull(kotlin::entryLabel)
        assertTrue(label("fun main() { }")!!.startsWith("main: "))
        assertTrue(label("fun main(vararg args: String) { }")!!.startsWith("main: "))
        assertEquals("main: A", label("class A { companion object { @JvmStatic fun main(args: Array<String>) { } } }"))
        assertNull(label("fun main(n: Int) { }"))
        assertNull(label("class A { fun main() { } }"))
    }

    // Look hard, in one version

    fun `test SQL`() {
        code("""fun f(db: Db) { db.run("  INSERT into orders values (?)") }""", "Writes to database")
        code("fun f(db: Db) { db.run(\"\"\"\n  update orders\n  set total = 0\n\"\"\") }", "Writes to database")
        code("fun f(db: Db) { db.run(\"delete from \$table\") }", "Writes to database")
        code("""fun f(db: Db) { db.run("select * from orders") }""")
        code("""fun f(db: Db) { db.run("Update your address") }""")
    }

    fun `test database`() {
        val jdbc = "import org.springframework.jdbc.core.JdbcTemplate\n"
        code("fun f(jdbc: JdbcTemplate) { jdbc.batchUpdate(sql()) }", "Writes to database", imports = jdbc)
        code("fun f(jdbc: JdbcTemplate) { jdbc.queryForList(sql()) }", imports = jdbc)
        code("fun f(jdbc: JdbcTemplate) { jdbc.batchUpdate(sql()) }", imports = "import my.own.JdbcTemplate\n")
        val more = "interface Orders : JpaRepository<String, Long>"
        code("fun f(orders: Orders) { orders.save(\"\") }", "Writes to database", imports = "import org.springframework.data.jpa.repository.JpaRepository\n", more = more)
        code("fun f(orders: Orders) { orders.save(\"\") }", more = "interface Orders { fun save(s: String) }")
    }

    fun `test hidden failure`() {
        code("fun f() { try { go() } catch (e: Exception) { /* fine */ } }", "Empty catch block")
        code("fun f() { try { go() } catch (e: Exception) { log(\"oops\") } }", "Exception swallowed")
        code("fun f(): Any? { try { return go() } catch (e: Exception) { log(e); return null } }", "Error turned into null")
        code("fun f(): Any? = try { go() } catch (e: Exception) { null }", "Error turned into null")
        code("fun f() { try { go() } catch (e: Exception) { log(\"oops\", e) } }")
        code("fun f() { try { go() } catch (e: Exception) { throw IllegalStateException() } }")
        code("fun f() { try { go() } catch (e: Exception) { error(\"bad\") } }")
        code("fun f() { try { go() } catch (e: InterruptedException) { Thread.currentThread().interrupt() } }")
    }

    fun `test leaving the application`() {
        code("fun f(c: HttpClient) { c.send(null, null) }", "Calls over HTTP", imports = "import java.net.http.HttpClient\n")
        code("fun f(t: KafkaTemplate<String, String>) { t.send(\"a\") }", "Sends a message", imports = "import org.springframework.kafka.core.KafkaTemplate\n")
        code("fun f(p: Path) { Files.writeString(p, \"a\") }", "Uses files", imports = "import java.nio.file.*\n")
        code("fun f(file: File) { file.readText() }", "Uses files", imports = "import java.io.File\n")
        code("fun f() { File(\"a\").writeText(\"b\") }", "Uses files", imports = "import java.io.File\n")
        code("fun f() { ProcessBuilder(\"ls\").start() }", "Starts a process")
        code("fun f(url: Page) { url.readText() }")
        code("fun f(c: Client) { c.send(null, null) }")
    }

    // Look hard, between two versions

    fun `test removed behaviour`() {
        changed("class A { fun f() { go() }\n fun g() { } }", "class A { fun g() { } }", "f(): Method deleted")
        changed("class A { fun f(n: Int) { require(n > 0); go() } }", "class A { fun f(n: Int) { go() } }", "f(Int): Validation removed")
        changed("class A { fun f(n: Int?) { n ?: throw Bad(); go() } }", "class A { fun f(n: Int?) { go() } }", "f(Int?): Validation removed")
        changed("class A { fun f(n: Int) { if (n < 0) throw Bad(); go() } }", "class A { fun f(n: Int) { go() } }", "f(Int): Validation removed")
        changed("class A { fun f(n: Int?) { n ?: return; go() } }", "class A { fun f(n: Int?) { go() } }", "f(Int?): Condition removed")
        changed("class A { fun f(n: Int) { if (n > 0 && open) go() } }", "class A { fun f(n: Int) { if (n > 0) go() } }", "f(Int): Condition removed")
        changed("class A { fun f(n: Int) { if (n > 0) go() } }", "class A { fun f(n: Int) { if (n > 1) go() } }")
    }

    fun `test changed contract`() {
        changed("class A { fun f(n: Int): Int { return n } }", "class A { fun f(n: Int): Long { return n } }", "f(Int): Public signature changed")
        changed("class A { fun f(n: Int): Int { return n } }", "class A { internal fun f(n: Int): Int { return n } }", "f(Int): Public signature changed")
        changed("class A { private fun f(n: Int): Int { return n } }", "class A { private fun f(n: Int): Long { return n } }")
        changed("internal class A { fun f(n: Int): Int { return n } }", "internal class A { fun f(n: Int): Long { return n } }")
        changed("class A { fun f(n: Int): Int { return n } }", "class A { fun f(n: Int): Int { return n + 1 } }")
        changed("class A { @GetMapping(\"/a\") fun f() { go() } }", "class A { @GetMapping(\"/b\") fun f() { go() } }", "f(): Endpoint path changed", imports = WEB)
        changed("class A { @GetMapping(\"/a\") fun f() { go() } }", "class A { @GetMapping(path = [\"/a\"]) fun f() { go() } }", imports = WEB)
    }

    fun `test changed access and transactions`() {
        val security = "import org.springframework.security.access.prepost.PreAuthorize\n"
        changed("class A { @PreAuthorize(\"x\") fun f() { go() } }", "class A { fun f() { go() } }", "f(): Access rule changed", imports = security)
        changed("class A { fun f() { go() } }", "@PreAuthorize(\"x\") class A { fun f() { go() } }", "A: Access rule changed", imports = security)
        val transactional = "import org.springframework.transaction.annotation.Transactional\n"
        changed("class A { @Transactional(readOnly = true) fun f() { go() } }", "class A { @Transactional fun f() { go() } }", "f(): Transaction rule changed", imports = transactional)
    }

    private fun parse(text: String) = kotlin.parse(project, text, "Version")
    private fun members(text: String) = kotlin.classesIn(parse(text)).single().members.map { "${it.kind.name.lowercase()} ${it.signature}" }

    private fun entry(member: String, expected: String?, on: String = "", imports: String = WEB + "import org.springframework.scheduling.annotation.Scheduled\nimport org.springframework.context.event.EventListener\nimport org.springframework.kafka.annotation.KafkaListener\n") {
        val cls = kotlin.classesIn(parse("$imports $on class A { $member }")).single { it.kind == ClassKind.CLASS }
        assertEquals(member, expected, kotlin.entryLabel(cls.members.single { it.kind == MemberKind.METHOD }))
    }

    private fun code(function: String, vararg expected: String, imports: String = "", more: String = "") {
        val cls = kotlin.classesIn(parse("$imports class A { $function }\n $more")).first()
        assertEquals(function, expected.toList(), kotlin.reasonsInCode(cls.members.single()))
    }

    private fun changed(old: String, new: String, vararg expected: String, imports: String = "") {
        val result = compare(kotlin.classesIn(parse("$imports $old")), kotlin.classesIn(parse("$imports $new")), kotlin)
        val actual = result.classes.flatMap { c -> c.reasons.map { "${c.id}: $it" } } + result.members.flatMap { m -> m.reasons.map { "${m.member.signature}: $it" } }
        assertEquals(new, expected.toList(), actual)
    }

    private companion object {
        const val WEB = "import org.springframework.web.bind.annotation.*\n"
    }
}
