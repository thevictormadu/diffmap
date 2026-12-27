package dev.codemap

import com.intellij.testFramework.fixtures.BasePlatformTestCase
import dev.codemap.analysis.GroovyAnalyzer
import dev.codemap.analysis.compare
import dev.codemap.model.ClassKind
import dev.codemap.model.MemberKind

/** The Groovy side of the declarations, entry points and look-hard rules. Neither Spring nor Groovy's library is there. */
class GroovyRulesTest : BasePlatformTestCase() {
    private val groovy = GroovyAnalyzer()

    // Declarations

    fun `test members`() {
        assertEquals(
            listOf(
                "field a: int", "property b (get, set)", "property c (get)", "property d (get, set)", "property e (get)", "constructor A(def, String)",
                "method f(def, int, String...)", "method getB2()", "constructor { }", "constructor static { }", "method the total is right()",
            ).sorted(),
            members(
                """class A { private int a; String b; final int c = 1; def d; private int e
                    A(x, String y) { }
                    def f(x, int n = 1, String... rest) { }
                    int getE() { e }
                    int getB2() { b.size() }
                    { println 1 }
                    static { println 2 }
                    void "the total is right"() { }
                }""",
            ).sorted(),
        )
    }

    fun `test classes`() = assertEquals(
        listOf("INTERFACE I", "INTERFACE T", "CLASS A", "CLASS N", "ENUM E"),
        groovy.classesIn(parse("interface I { }\ntrait T { }\nclass A { static class N { }\n def x = new Object() { def y() { } } }\nenum E { X, Y }")).map { "${it.kind} ${it.name}" },
    )

    fun `test enum constants`() = assertEquals(listOf("field X", "field Y"), members("enum E { X, Y }"))

    fun `test a script`() {
        val box = groovy.classesIn(parse("import java.util.List\ndef n = 1\nprintln n\ndef help(x) { }\nclass A { }")).single { it.kind == ClassKind.FILE }
        assertEquals(listOf("run()", "help(def)"), box.members.map { it.signature })
        assertEquals(2, box.members.first().elements.size)
    }

    fun `test a build script is not mapped`() {
        assertTrue(groovy.handles("a/B.groovy"))
        assertFalse(groovy.handles("build.gradle"))
    }

    fun `test the type of a field is part of it`() {
        val result = compare(groovy.classesIn(parse("class A { int a }")), groovy.classesIn(parse("class A { long a }")), groovy)
        assertEquals(listOf("a (get, set)"), result.members.map { it.member.signature })
    }

    // Entry points

    fun `test entry points`() {
        entry("@PostMapping def f() { }", "POST /orders", on = "@RequestMapping('/orders')")
        entry("@GetMapping(\"/{id}\") def f() { }", "GET /orders/{id}", on = "@RequestMapping(path = ['orders/'])")
        entry("@RequestMapping(value = '/x', method = [RequestMethod.PUT]) def f() { }", "PUT /x")
        entry("@GetMapping(['/a', '/b']) def f() { }", "GET /a, /b")
        entry("@Scheduled(cron = '0') void f() { }", "Scheduled: A.f()")
        entry("@KafkaListener(topics = ['t']) void f(String s) { }", "Message: A.f()")
        entry("def f() { }", null)
        entry("static void main(String[] args) { }", "main: A")
        entry("static main(args) { }", "main: A")
        entry("@GetMapping def f() { }", null, imports = "import my.own.GetMapping\n")
    }

    // Look hard, in one version

    fun `test SQL`() {
        code("def f(db) { db.run('  INSERT into orders values (?)') }", "Writes to database")
        code("def f(db) { db.run('''\n  update orders\n  set total = 0\n''') }", "Writes to database")
        code("def f(db, t) { db.run(\"delete from \${t}\") }", "Writes to database")
        code("def f(db) { db.run('delete ' + 'from orders') }", "Writes to database")
        code("def f(db) { db.run('select * from orders') }")
        code("def f(db) { db.run('Update your address') }")
    }

    fun `test database`() {
        val jdbc = "import org.springframework.jdbc.core.JdbcTemplate\n"
        code("def f(JdbcTemplate jdbc) { jdbc.batchUpdate(sql()) }", "Writes to database", imports = jdbc)
        code("def f(JdbcTemplate jdbc) { jdbc.queryForList(sql()) }", imports = jdbc)
        code("def f(JdbcTemplate jdbc) { jdbc.batchUpdate(sql()) }", imports = "import my.own.JdbcTemplate\n")
        code("def f(Orders orders) { orders.save('') }", "Writes to database", imports = "import org.springframework.data.jpa.repository.JpaRepository\n", more = "interface Orders extends JpaRepository<String, Long> { }")
        code("def f(Orders orders) { orders.save('') }", more = "interface Orders { void save(String s) }")
    }

    fun `test hidden failure`() {
        code("def f() { try { go() } catch (Exception e) { /* fine */ } }", "Empty catch block")
        code("def f() { try { go() } catch (e) { log('oops') } }", "Exception swallowed")
        code("def f() { try { return go() } catch (e) { log(e); return null } }", "Error turned into null")
        code("def f() { try { go() } catch (e) { null } }", "Error turned into null")
        code("def f() { try { go() } catch (e) { log('oops', e) } }")
        code("def f() { try { go() } catch (e) { log(\"oops \$e\") } }")
        code("def f() { try { go() } catch (e) { throw new IllegalStateException() } }")
        code("def f() { try { go() } catch (e) { run { throw e } } }")
    }

    fun `test leaving the application`() {
        code("def f(HttpClient c) { c.send(null, null) }", "Calls over HTTP", imports = "import java.net.http.HttpClient\n")
        code("def f(KafkaTemplate t) { t.send('a') }", "Sends a message", imports = "import org.springframework.kafka.core.KafkaTemplate\n")
        code("def f() { new File('a').text = 'b' }", "Uses files")
        code("def f(File file) { file.eachLine { println it } }", "Uses files")
        code("def f() { new FileWriter('a') }", "Uses files")
        code("def f() { 'ls -l'.execute() }", "Starts a process")
        code("def f() { new ProcessBuilder('ls').start() }", "Starts a process")
        code("def f(Page page) { page.text }")
        code("def f(command) { command.execute() }")
    }

    // Look hard, between two versions

    fun `test removed behaviour`() {
        changed("class A { def f() { go() }\n def g() { } }", "class A { def g() { } }", "f(): Method deleted")
        changed("class A { private String a\n String getA() { a } }", "class A { String a }")
        changed("class A { def f(n) { assert n > 0; go() } }", "class A { def f(n) { go() } }", "f(def): Validation removed")
        changed("class A { def f(n) { if (n < 0) throw new Bad(); go() } }", "class A { def f(n) { go() } }", "f(def): Validation removed")
        changed("class A { def f(n) { if (n > 0 && open) go() } }", "class A { def f(n) { if (n > 0) go() } }", "f(def): Condition removed")
        changed("class A { def f(n) { n ? go() : null } }", "class A { def f(n) { go() } }", "f(def): Condition removed")
        changed("class A { def f(n) { if (n > 0) go() } }", "class A { def f(n) { if (n > 1) go() } }")
    }

    fun `test changed contract`() {
        changed("class A { int f(int n) { n } }", "class A { long f(int n) { n } }", "f(int): Public signature changed")
        changed("class A { int f(int n) { n } }", "class A { private int f(int n) { n } }", "f(int): Public signature changed")
        changed("class A { int f(int n = 1) { n } }", "class A { int f(int n) { n } }", "f(int): Public signature changed")
        changed("class A { private int f(int n) { n } }", "class A { private long f(int n) { n } }")
        changed("class A { int f(int n) { n } }", "class A { int f(int n) { n + 1 } }")
        changed("class A { @GetMapping('/a') def f() { go() } }", "class A { @GetMapping('/b') def f() { go() } }", "f(): Endpoint path changed", imports = WEB)
        changed("class A { @GetMapping('/a') def f() { go() } }", "class A { @GetMapping(path = ['/a']) def f() { go() } }", imports = WEB)
    }

    fun `test changed access and transactions`() {
        val security = "import org.springframework.security.access.prepost.PreAuthorize\n"
        changed("class A { @PreAuthorize('x') def f() { go() } }", "class A { def f() { go() } }", "f(): Access rule changed", imports = security)
        changed("class A { def f() { go() } }", "@PreAuthorize('x') class A { def f() { go() } }", "A: Access rule changed", imports = security)
        val transactional = "import org.springframework.transaction.annotation.Transactional\n"
        changed("class A { @Transactional(readOnly = true) def f() { go() } }", "class A { @Transactional def f() { go() } }", "f(): Transaction rule changed", imports = transactional)
    }

    private fun parse(text: String) = groovy.parse(project, text, "Version")
    private fun members(text: String) = groovy.classesIn(parse(text)).single().members.map { "${it.kind.name.lowercase()} ${it.signature}" }

    private fun entry(member: String, expected: String?, on: String = "", imports: String = WEB + "import org.springframework.scheduling.annotation.Scheduled\nimport org.springframework.kafka.annotation.KafkaListener\n") {
        val cls = groovy.classesIn(parse("$imports $on class A { $member }")).single()
        assertEquals(member, expected, groovy.entryLabel(cls.members.single { it.kind == MemberKind.METHOD }))
    }

    private fun code(function: String, vararg expected: String, imports: String = "", more: String = "") {
        val cls = groovy.classesIn(parse("$imports class A { $function }\n $more")).first()
        assertEquals(function, expected.toList(), groovy.reasonsInCode(cls.members.single()))
    }

    private fun changed(old: String, new: String, vararg expected: String, imports: String = "") {
        val result = compare(groovy.classesIn(parse("$imports $old")), groovy.classesIn(parse("$imports $new")), groovy)
        val actual = result.classes.flatMap { c -> c.reasons.map { "${c.id}: $it" } } + result.members.flatMap { m -> m.reasons.map { "${m.member.signature}: $it" } }
        assertEquals(new, expected.toList(), actual)
    }

    private companion object {
        const val WEB = "import org.springframework.web.bind.annotation.*\n"
    }
}
