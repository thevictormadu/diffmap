package dev.diffmap.analysis

import com.intellij.lang.javascript.JavaScriptSupportLoader
import com.intellij.lang.ecmascript6.psi.ES6ExportDeclaration
import com.intellij.lang.javascript.psi.JSFile
import com.intellij.lang.javascript.psi.ecma6.TypeScriptModule
import com.intellij.openapi.project.Project
import com.intellij.psi.PsiElement
import com.intellij.psi.PsiFile
import com.intellij.psi.PsiFileFactory
import com.intellij.psi.search.GlobalSearchScope
import dev.diffmap.attention.jsReasonsInChange
import dev.diffmap.attention.jsReasonsInCode
import dev.diffmap.flow.jsEntryLabel
import dev.diffmap.flow.nestLayer

private val EXTENSIONS = setOf("js", "mjs", "cjs", "jsx", "ts", "mts", "cts", "tsx")

/** Written by a tool, or only a description of code that is elsewhere. */
private val NOT_WRITTEN_HERE = Regex(""".*(\.d\.[cm]?ts|\.d\.\w+\.ts|[.-]min\.[cm]?js|\.(generated|gen)\.\w+|\.bundle\.js)""")
private val TEST_NAME = Regex(""".*[.-](test|spec|cy)\.\w+""")

/** Reads JavaScript and TypeScript, with JSX, through their shared syntax tree and the IDE's ordinary references. */
internal class JsAnalyzer : LanguageAnalyzer {
    override val name get() = "JavaScript/TypeScript"

    override val inSourceFolders get() = false

    override fun handles(path: String) =
        path.substringAfterLast('.') in EXTENSIONS && !NOT_WRITTEN_HERE.matches(path) && "node_modules" !in path.split('/')

    /** What Jest and Vitest look for. */
    override fun isTest(path: String) = TEST_NAME.matches(path.substringAfterLast('/')) || "__tests__" in path.split('/')

    override fun parse(project: Project, text: String, path: String): PsiFile {
        val extension = path.substringAfterLast('.')
        val language = when (extension) {
            "ts", "mts", "cts" -> JavaScriptSupportLoader.TYPESCRIPT
            "tsx" -> JavaScriptSupportLoader.TYPESCRIPT_JSX
            else -> JavaScriptSupportLoader.ECMA_SCRIPT_6
        }
        return PsiFileFactory.getInstance(project).createFileFromText("Version.$extension", language, text, false, false)
    }

    override fun classesIn(file: PsiFile) = (file as? JSFile)?.let { layoutOf(it).boxes }.orEmpty()

    /** Most of what is outside a class has a row, and with that a box for the file. What is only passed on or described has none. */
    override fun hasOnlyClasses(file: PsiFile) =
        file.children.none { it is TypeScriptModule || it is ES6ExportDeclaration && it.fromClause != null }

    /** The folder, because there are no packages. */
    override fun packageOf(file: PsiFile) = "/" + pathInProject(file).substringBeforeLast('/', "")
    override fun layerOf(file: PsiFile) = (file as? JSFile)?.let(::nestLayer)

    override fun memberOf(declaration: PsiElement) = jsMemberOf(declaration)
    override fun enclosingMember(element: PsiElement) = jsMemberAround(element)
    override fun enclosingClass(element: PsiElement) = jsBoxAround(element)

    override fun outgoingFrom(member: CodeMember, inProject: (PsiElement) -> Boolean) = jsOutgoing(member as JsMember, inProject)
    override fun findCallers(member: CodeMember, scope: GlobalSearchScope, limit: Int, inProject: (PsiElement) -> Boolean) =
        jsCallers(member as JsMember, scope, limit, inProject)
    override fun findImplementations(member: CodeMember, scope: GlobalSearchScope, limit: Int) = jsImplementations(member, scope, limit)

    override fun entryLabel(member: CodeMember) = jsEntryLabel(member as JsMember)

    override fun reasonsInCode(member: CodeMember) = jsReasonsInCode(member as JsMember)
    override fun reasonsInChange(old: CodeMember, new: CodeMember) = if (old is JsMember && new is JsMember) jsReasonsInChange(old, new) else emptyList()
    override fun reasonsInChange(old: CodeClass, new: CodeClass) = if (old is JsClass && new is JsClass) jsReasonsInChange(old, new) else emptyList()
}
