package dev.codemap

import com.intellij.psi.PsiFile
import com.intellij.testFramework.fixtures.BasePlatformTestCase
import dev.codemap.analysis.CodeClass
import dev.codemap.analysis.GroovyAnalyzer
import dev.codemap.analysis.JavaAnalyzer
import dev.codemap.analysis.JsAnalyzer
import dev.codemap.analysis.KotlinAnalyzer
import dev.codemap.analysis.LanguageAnalyzer
import dev.codemap.analysis.PyAnalyzer
import dev.codemap.analysis.compare
import dev.codemap.model.ClassKind
import dev.codemap.model.MapClass
import dev.codemap.model.MapFile
import dev.codemap.model.MapModel
import dev.codemap.model.Status
import dev.codemap.view.ViewOptions
import dev.codemap.view.project
import dev.codemap.ui.TreeMapView
import dev.codemap.ui.buildTree
import javax.swing.tree.DefaultMutableTreeNode

/** Interfaces and abstract classes are told apart by the code, and never by their names. */
class ClassMarkTest : BasePlatformTestCase() {
    fun `test Java`() = check(
        JavaAnalyzer(), "A.java", "interface Port { } abstract class Base { } class AbstractThing { } enum E { X { void a() { } }; abstract void a(); } record R(int a) { } @interface Note { }",
        "Port" to "INTERFACE", "Base" to "abstract", "AbstractThing" to "CLASS", "E" to "ENUM", "R" to "RECORD", "Note" to "INTERFACE",
    )

    fun `test Kotlin`() = check(
        KotlinAnalyzer(), "a.kt", "interface Port\nabstract class Base\nsealed class Result\nsealed interface Step\nopen class IThing\nobject One",
        "Port" to "INTERFACE", "Base" to "abstract", "Result" to "abstract", "Step" to "INTERFACE", "IThing" to "CLASS", "One" to "OBJECT",
    )

    // Groovy makes an interface of a trait.
    fun `test Groovy`() = check(
        GroovyAnalyzer(), "a.groovy", "interface Port { }\nabstract class Base { }\nclass Thing { }\ntrait Flies { abstract void fly() }", "Port" to "INTERFACE", "Base" to "abstract", "Thing" to "CLASS", "Flies" to "INTERFACE",
    )

    fun `test TypeScript`() = check(
        JsAnalyzer(), "a.ts", "interface Port { a(): void }\nexport abstract class Base { abstract a(): void }\nclass Thing { }", "Port" to "INTERFACE", "Base" to "abstract", "Thing" to "CLASS",
    )

    fun `test Python`() = check(
        PyAnalyzer(), "a.py", "import abc\nfrom abc import ABC, abstractmethod\nclass Port(Protocol): pass\nclass Base(ABC): pass\nclass Meta(metaclass=abc.ABCMeta): pass\nclass Own:\n    @abstractmethod\n    def a(self): pass\nclass AbstractThing: pass",
        "Port" to "INTERFACE", "Base" to "abstract", "Meta" to "abstract", "Own" to "abstract", "AbstractThing" to "CLASS",
    )

    fun `test the mark is drawn, and said in words in the tree`() {
        val file = MapFile("a", path = "a", status = Status.CHANGED)
        val classes = listOf(
            MapClass("P", "a", name = "Port", kind = ClassKind.INTERFACE, status = Status.CHANGED), MapClass("B", "a", name = "Base", kind = ClassKind.CLASS, status = Status.CHANGED, abstract = true),
            MapClass("T", "a", name = "Thing", kind = ClassKind.CLASS, status = Status.CHANGED), MapClass("E", "a", name = "Kind", kind = ClassKind.ENUM, status = Status.CHANGED),
        )
        val picture = project(MapModel(files = listOf(file), classes = classes, members = emptyList(), edges = emptyList()), ViewOptions()).picture
        assertEquals(listOf("Port" to "interface", "Base" to "abstract class", "Thing" to null, "enum Kind" to null), picture.classes.map { it.title to it.mark })
        val said = buildTree(picture).depthFirstEnumeration().toList().mapNotNull { ((it as DefaultMutableTreeNode).userObject as? TreeMapView.Entry)?.text }
        assertTrue("$said", said.containsAll(listOf("interface Port", "abstract class Base", "Thing", "enum Kind")))
    }

    private fun check(language: LanguageAnalyzer, name: String, code: String, vararg expected: Pair<String, String>) {
        val file: PsiFile = myFixture.configureByText(name, code)
        fun classes(): List<CodeClass> = language.classesIn(file).filter { it.kind != ClassKind.FILE }
        val found = compare(emptyList(), classes(), language).classes.map { it.name to if (it.abstract) "abstract" else it.kind.name }
        assertEquals(expected.toList(), found)
    }
}
