package dev.diffmap

import com.intellij.lang.java.JavaLanguage
import com.intellij.psi.PsiFileFactory
import com.intellij.psi.PsiJavaFile
import com.intellij.testFramework.fixtures.BasePlatformTestCase
import dev.diffmap.analysis.classesIn
import dev.diffmap.analysis.compareJava
import dev.diffmap.analysis.membersOf
import dev.diffmap.attention.reasonsInCode

/** Every rule has at least one case that triggers it and one that does not. Spring is not on the classpath here. */
class AttentionTest : BasePlatformTestCase() {
    // Changes stored data

    fun `test SQL that writes`() = code("""void f(Db db) { db.run("  INSERT into orders values (?)"); }""", "Writes to database")
    fun `test SQL in pieces`() = code("""void f(Db db) { db.run("update orders " + "set total = 0"); }""", "Writes to database")
    fun `test SQL that reads`() = code("""void f(Db db) { db.run("select * from orders"); }""")
    fun `test text that only starts like SQL`() = code("""void f(Db db) { db.run("Update your address"); }""")

    fun `test a template that writes`() = code("void f(JdbcTemplate jdbc) { jdbc.batchUpdate(sql()); }", "Writes to database", imports = JDBC)
    fun `test a template that reads`() = code("void f(JdbcTemplate jdbc) { jdbc.queryForList(sql()); }", imports = JDBC)
    fun `test another class with the same name`() = code("void f(JdbcTemplate jdbc) { jdbc.batchUpdate(sql()); }", imports = "import my.own.JdbcTemplate;")

    fun `test a Spring Data save`() =
        code("void f(Orders orders) { orders.save(null); }", "Writes to database", imports = DATA, more = "interface Orders extends JpaRepository<String, Long> { }")
    fun `test a Spring Data read`() =
        code("void f(Orders orders) { orders.findAll(); }", imports = DATA, more = "interface Orders extends JpaRepository<String, Long> { }")
    fun `test save on something else`() = code("void f(Orders orders) { orders.save(null); }", more = "interface Orders { void save(String s); }")

    fun `test Transactional changed`() = changed(
        "class A { @Transactional(readOnly = true) void f() { go(); } }", "class A { @Transactional void f() { go(); } }",
        "f(): Transaction rule changed", imports = "import org.springframework.transaction.annotation.Transactional;",
    )
    fun `test Transactional kept`() = changed(
        "class A { @Transactional void f() { go(); } }", "class A { @Transactional void f() { stop(); } }",
        imports = "import org.springframework.transaction.annotation.Transactional;",
    )

    // Touches access or secrets

    fun `test security annotation removed`() = changed(
        "class A { @PreAuthorize(\"x\") void f() { go(); } }", "class A { void f() { go(); } }",
        "f(): Access rule changed", imports = SECURITY,
    )
    fun `test security annotation edited through a star import`() = changed(
        "class A { @PreAuthorize(\"x\") void f() { go(); } }", "class A { @PreAuthorize(\"y\") void f() { go(); } }",
        "f(): Access rule changed", imports = "import org.springframework.security.access.prepost.*;",
    )
    fun `test security annotation on the class`() = changed(
        "class A { void f() { go(); } }", "@PreAuthorize(\"x\") class A { void f() { go(); } }", "A: Access rule changed", imports = SECURITY,
    )
    fun `test security annotation kept`() = changed(
        "class A { @PreAuthorize(\"x\") void f() { go(); } }", "class A { @PreAuthorize( \"x\" ) void f() { stop(); } }", imports = SECURITY,
    )

    // Hides failure

    fun `test empty catch`() = code("void f() { try { go(); } catch (Exception e) { /* fine */ } }", "Empty catch block")
    fun `test swallowed exception`() = code("void f() { try { go(); } catch (Exception e) { log(\"oops\"); } }", "Exception swallowed")
    fun `test error turned into null`() = code("Object f() { try { return go(); } catch (Exception e) { log(e); return null; } }", "Error turned into null")
    fun `test logged exception`() = code("void f() { try { go(); } catch (Exception e) { log(\"oops\", e); } }")
    fun `test rethrown exception`() = code("void f() { try { go(); } catch (Exception e) { throw new IllegalStateException(); } }")
    fun `test interrupted again`() = code("void f() { try { go(); } catch (InterruptedException e) { Thread.currentThread().interrupt(); } }")

    // Leaves the application

    fun `test HTTP`() = code("void f(HttpClient c) { c.send(null, null); }", "Calls over HTTP", imports = "import java.net.http.HttpClient;")
    fun `test message`() = code("void f(KafkaTemplate<String, String> t) { t.send(\"a\"); }", "Sends a message", imports = "import org.springframework.kafka.core.KafkaTemplate;")
    fun `test file`() = code("void f(Path p) { Files.writeString(p, \"a\"); }", "Uses files", imports = "import java.nio.file.*;")
    fun `test process`() = code("void f() { new ProcessBuilder(\"ls\").start(); }", "Starts a process")
    fun `test path without touching a file`() = code("Path f() { return Path.of(\"a\"); }", imports = "import java.nio.file.*;")
    fun `test send on something else`() = code("void f(Client c) { c.send(null, null); }")

    // Removes behaviour

    fun `test method deleted`() = changed("class A { void f() { go(); } void g() { } }", "class A { void g() { } }", "f(): Method deleted")
    fun `test validation removed`() = changed(
        "class A { void f(int n) { if (n < 0) { throw new Bad(); } go(); } }", "class A { void f(int n) { go(); } }", "f(int): Validation removed",
    )
    fun `test part of a condition removed`() = changed(
        "class A { void f(int n) { if (n > 0 && open) { go(); } } }", "class A { void f(int n) { if (n > 0) { go(); } } }", "f(int): Condition removed",
    )
    fun `test validation annotation removed`() = changed(
        "class A { void f(@Valid String s) { go(); } }", "class A { void f(String s) { go(); } }",
        "f(String): Validation removed", imports = "import jakarta.validation.Valid;",
    )
    fun `test condition edited`() = changed("class A { void f(int n) { if (n > 0) { go(); } } }", "class A { void f(int n) { if (n > 1) { go(); } } }")
    fun `test condition added`() = changed("class A { void f(int n) { go(); } }", "class A { void f(int n) { if (n > 1) { go(); } } }")

    // Changes a contract

    fun `test public signature changed`() = changed(
        "public class A { public int f(int n) { return n; } }", "public class A { public long f(int n) { return n; } }", "f(int): Public signature changed",
    )
    fun `test no longer public`() = changed(
        "public class A { public int f(int n) { return n; } }", "public class A { int f(int n) { return n; } }", "f(int): Public signature changed",
    )
    fun `test endpoint path changed`() = changed(
        "class A { @GetMapping(\"/a\") void f() { go(); } }", "class A { @GetMapping(\"/b\") void f() { go(); } }",
        "f(): Endpoint path changed", imports = WEB,
    )
    fun `test endpoint path of the class changed`() = changed(
        "@RequestMapping(\"/a\") class A { void f() { go(); } }", "@RequestMapping(\"/b\") class A { void f() { go(); } }",
        "A: Endpoint path changed", imports = WEB,
    )
    fun `test endpoint written another way`() = changed(
        "class A { @GetMapping(\"/a\") void f() { go(); } }", "class A { @GetMapping(path = \"/a\") void f() { go(); } }", imports = WEB,
    )
    fun `test private signature changed`() = changed(
        "public class A { private int f(int n) { return n; } }", "public class A { private long f(int n) { return n; } }",
    )
    fun `test public body changed`() = changed(
        "public class A { public int f(int n) { return n; } }", "public class A { public int f(int n) { return n + 1; } }",
    )

    private fun parse(text: String) =
        PsiFileFactory.getInstance(project).createFileFromText("A.java", JavaLanguage.INSTANCE, text, false, false) as PsiJavaFile

    /** The reasons that come from the code of one method alone. */
    private fun code(method: String, vararg expected: String, imports: String = "", more: String = "") {
        val cls = classesIn(parse("$imports class A { $method } $more")).first()
        assertEquals(expected.toList(), reasonsInCode(membersOf(cls).single()))
    }

    /** The reasons that come from comparing two versions. */
    private fun changed(old: String, new: String, vararg expected: String, imports: String = "") {
        val result = compareJava(parse("$imports $old"), parse("$imports $new"))
        val actual = result.classes.flatMap { c -> c.reasons.map { "${c.id}: $it" } } +
            result.members.flatMap { m -> m.reasons.map { "${m.member.signature}: $it" } }
        assertEquals(expected.toList(), actual)
    }

    private companion object {
        const val JDBC = "import org.springframework.jdbc.core.JdbcTemplate;"
        const val DATA = "import org.springframework.data.jpa.repository.JpaRepository;"
        const val SECURITY = "import org.springframework.security.access.prepost.PreAuthorize;"
        const val WEB = "import org.springframework.web.bind.annotation.*;"
    }
}
