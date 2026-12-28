package dev.diffmap

import com.intellij.lang.java.JavaLanguage
import com.intellij.psi.PsiFileFactory
import com.intellij.psi.PsiJavaFile
import com.intellij.testFramework.fixtures.BasePlatformTestCase
import dev.diffmap.analysis.compareJava

class JavaComparisonTest : BasePlatformTestCase() {
    fun `test whitespace is not a change`() = check(
        "class A { int f(int a) { return a + 1; } }",
        "class A {\n  int f( int a )\n  {\n    return a+1;\n  }\n}",
    )

    fun `test an edited body is a change`() = check(
        "class A { int f(int a) { return a + 1; } }",
        "class A { int f(int a) { return a + 2; } }",
        "changed f(int)",
    )

    fun `test a rename with nearly the same body is one change`() = check(
        "class A { int sum(int[] n) { int t = 0; for (int i : n) { t += i; } return t; } }",
        "class A { int total(int[] n) { int t = 0; for (int i : n) { t += i; } return t; } }",
        "changed total(int[]) from sum(int[])",
    )

    fun `test a different body is deleted plus new`() = check(
        "class A { int sum(int[] n) { int t = 0; for (int i : n) { t += i; } return t; } }",
        "class A { String join(int[] n) { return String.join(\",\", java.util.Arrays.toString(n), \"end\", \"x\", \"y\"); } }",
        "deleted sum(int[])", "new join(int[])",
    )

    fun `test short methods are not paired by chance`() = check(
        "class A { void start() { go(); } }",
        "class A { void stop() { go(); } }",
        "deleted start()", "new stop()",
    )

    fun `test a renamed class keeps its members`() = check(
        "class A { A(int n) { use(n); } void f() { go(); } static class In { void g() { go(); } } }",
        "class B { B(int n) { use(n); } void f() { go(); } static class In { void g() { go(); } } }",
        "class changed B",
        "changed B(int) from A(int)",
    )

    fun `test moving to another package changes no member`() = check(
        "package a; class A { void f() { go(); } }",
        "package b; class A { void f() { go(); } }",
    )

    fun `test a getter and setter are one property`() = check(
        "class A { private int n; int getN() { return n; } void setN(int n) { this.n = n; } }",
        "class A { private int n; int getN() { return n; } void setN(int n) { if (n > 0) this.n = n; } }",
        "changed n (get)", "new setN(int)",
    )

    fun `test record components and enum constants`() = check(
        "record A(int x) { A { } } enum E { ONE }",
        "record A(int x, int y) { A { } } enum E { ONE, TWO }",
        "changed A(int, int) from A(int)", "new TWO", "new y (get)",
    )

    fun `test nested types and interfaces`() = check(
        "interface I { void a(); } class A { }",
        "interface I { void a(); void b(); } class A { enum Mode { ON } }",
        "class new A.Mode", "new ON", "new b()",
    )

    private fun check(old: String, new: String, vararg expected: String) {
        fun parse(text: String) =
            PsiFileFactory.getInstance(project).createFileFromText("A.java", JavaLanguage.INSTANCE, text, false, false) as PsiJavaFile
        val result = compareJava(parse(old), parse(new))
        val actual = result.classes.filter { it.status.name != "EXISTING" }.map { "class ${it.status.name.lowercase()} ${it.id}" } +
            result.members.map { "${it.status.name.lowercase()} ${it.member.signature}" + it.renamedFrom?.let { r -> " from $r" }.orEmpty() }
        assertEquals(expected.sorted().joinToString("\n"), actual.sorted().joinToString("\n"))
    }
}
