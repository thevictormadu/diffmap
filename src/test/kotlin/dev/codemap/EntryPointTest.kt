package dev.codemap

import com.intellij.lang.java.JavaLanguage
import com.intellij.psi.PsiFileFactory
import com.intellij.psi.PsiJavaFile
import com.intellij.psi.impl.PsiManagerEx
import com.intellij.psi.impl.source.PsiFileImpl
import com.intellij.testFramework.fixtures.BasePlatformTestCase
import dev.codemap.analysis.JavaAnalyzer
import dev.codemap.flow.entryLabel

class EntryPointTest : BasePlatformTestCase() {
    fun `test web mappings`() {
        check("@PostMapping void f() { }", "POST /orders", on = "@RequestMapping(\"/orders\")")
        check("@GetMapping(\"/{id}\") void f() { }", "GET /orders/{id}", on = "@RequestMapping(path = \"orders/\")")
        check("@RequestMapping(value = \"/x\", method = RequestMethod.PUT) void f() { }", "PUT /x")
        check("@RequestMapping(\"/x\") void f() { }", "Any method /x")
        check("@GetMapping({\"/a\", \"/b\"}) void f() { }", "GET /a, /b")
        check("static final String P = \"/a\"; @DeleteMapping(P + \"/b\") void f() { }", "DELETE /a/b")
        check("@GetMapping void f() { }", "GET /")
    }

    fun `test the other entry points`() {
        check("@Scheduled(cron = \"0 0 3 * * *\") void f() { }", "Scheduled: A.f()")
        check("@EventListener void f(String s) { }", "Event: A.f()")
        check("@KafkaListener(topics = \"t\") void f(String s) { }", "Message: A.f()")
        check("public static void main(String[] args) { }", "main: A")
    }

    fun `test ordinary methods are not entry points`() {
        check("void f() { }", null)
        check("@Override void f() { }", null)
        check("void main(String[] args) { }", null)
        check("@GetMapping void f() { }", null, imports = "import my.own.GetMapping;")
    }

    fun `test annotations are recognised before a file is parsed`() {
        fun fresh(name: String, text: String): PsiJavaFile {
            val file = myFixture.addFileToProject(name, text).virtualFile
            // Reading it again leaves the IDE with only its outline.
            (psiManager as PsiManagerEx).dropPsiCaches()
            (psiManager as PsiManagerEx).fileManager.setViewProvider(file, null)
            return (psiManager.findFile(file) as PsiJavaFile).also { assertFalse((it as PsiFileImpl).isContentsLoaded) }
        }
        assertEquals("Service", JavaAnalyzer().layerOf(fresh("B.java", "import org.springframework.stereotype.Service; @Service class B { }")))
        val mapped = fresh("C.java", "import org.springframework.web.bind.annotation.*; @RequestMapping(\"/c\") class C { @GetMapping(\"/x\") void f() { } }")
        assertEquals("GET /c/x", entryLabel(mapped.classes.single().methods.single()))
    }

    private fun check(
        members: String, expected: String?, on: String = "",
        imports: String = "import org.springframework.web.bind.annotation.*; import org.springframework.scheduling.annotation.Scheduled; " +
            "import org.springframework.context.event.EventListener; import org.springframework.kafka.annotation.KafkaListener;",
    ) {
        val file = PsiFileFactory.getInstance(project)
            .createFileFromText("A.java", JavaLanguage.INSTANCE, "$imports $on class A { $members }", false, false) as PsiJavaFile
        assertEquals(expected, entryLabel(file.classes.single().methods.single()))
    }
}
