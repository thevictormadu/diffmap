package dev.diffmap.analysis

import com.intellij.openapi.project.Project
import com.intellij.psi.PsiElement
import com.intellij.psi.PsiFile
import com.intellij.psi.PsiFileFactory
import com.intellij.psi.search.GlobalSearchScope
import com.jetbrains.python.PythonLanguage
import com.jetbrains.python.psi.PyFile
import dev.diffmap.attention.pyReasonsInChange
import dev.diffmap.attention.pyReasonsInCode
import dev.diffmap.flow.pyEntryLabel

/** Installed packages, and code a tool wrote. */
private val NOT_WRITTEN_HERE = setOf("site-packages", "__pycache__", "node_modules", ".venv", ".tox", ".nox")
private val GENERATED = Regex(""".*_pb2(_grpc)?\.py""")
private val TEST_NAME = Regex("""test_.*\.py|.*_test\.py|tests\.py|conftest\.py""")

/** Reads Python through its syntax tree and the IDE's own idea of types. */
internal class PyAnalyzer : LanguageAnalyzer {
    override val name get() = "Python"
    override val inSourceFolders get() = false

    override fun handles(path: String) = path.endsWith(".py") && !GENERATED.matches(path) && path.split('/').none { it in NOT_WRITTEN_HERE }

    /** What pytest and unittest look for. */
    override fun isTest(path: String) = TEST_NAME.matches(path.substringAfterLast('/')) || path.split('/').dropLast(1).any { it == "tests" || it == "test" }

    override fun parse(project: Project, text: String, path: String): PsiFile =
        PsiFileFactory.getInstance(project).createFileFromText("Version.py", PythonLanguage.getInstance(), text, false, false)

    override fun classesIn(file: PsiFile) = (file as? PyFile)?.let { pyLayoutOf(it).boxes }.orEmpty()

    /** Everything else at the top has a row, and with that a box for the file. */
    override fun hasOnlyClasses(file: PsiFile) = true
    override fun packageOf(file: PsiFile) = "/" + pathInProject(file).substringBeforeLast('/', "")

    override fun memberOf(declaration: PsiElement) = pyMemberOf(declaration)
    override fun enclosingMember(element: PsiElement) = pyMemberAround(element)
    override fun enclosingClass(element: PsiElement) = pyBoxAround(element)

    override fun outgoingFrom(member: CodeMember, inProject: (PsiElement) -> Boolean) = pyOutgoing(member as PyMember, inProject)
    override fun findCallers(member: CodeMember, scope: GlobalSearchScope, limit: Int, inProject: (PsiElement) -> Boolean) =
        pyCallers(member as PyMember, scope, limit, inProject)
    override fun findImplementations(member: CodeMember, scope: GlobalSearchScope, limit: Int) = pyImplementations(member as PyMember, scope, limit)

    override fun entryLabel(member: CodeMember) = pyEntryLabel(member as PyMember)

    override fun reasonsInCode(member: CodeMember) = pyReasonsInCode(member as PyMember)
    override fun reasonsInChange(old: CodeMember, new: CodeMember) = if (old is PyMember && new is PyMember) pyReasonsInChange(old, new) else emptyList()
    override fun reasonsInChange(old: CodeClass, new: CodeClass) = if (old is PyBox && new is PyBox) pyReasonsInChange(old, new) else emptyList()
}
