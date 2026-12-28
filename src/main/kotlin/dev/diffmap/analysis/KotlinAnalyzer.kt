package dev.diffmap.analysis

import com.intellij.openapi.project.Project
import com.intellij.psi.PsiElement
import com.intellij.psi.PsiFile
import com.intellij.psi.PsiFileFactory
import com.intellij.psi.search.GlobalSearchScope
import dev.diffmap.attention.kotlinReasonsInChange
import dev.diffmap.attention.kotlinReasonsInCode
import dev.diffmap.flow.kotlinEntryLabel
import org.jetbrains.kotlin.idea.KotlinLanguage
import org.jetbrains.kotlin.psi.KtClassOrObject
import org.jetbrains.kotlin.psi.KtFile

/**
 * Reads Kotlin through its syntax tree and the IDE's ordinary references. UAST, the shared view of JVM languages, sees no
 * classes in a version held as text, so it is only used to find what a method overrides.
 */
internal class KotlinAnalyzer : LanguageAnalyzer {
    override val name get() = "Kotlin"

    /** Not scripts, such as `build.gradle.kts`. */
    override fun handles(path: String) = path.endsWith(".kt")

    override fun parse(project: Project, text: String, path: String): PsiFile =
        PsiFileFactory.getInstance(project).createFileFromText("Version.kt", KotlinLanguage.INSTANCE, text, false, false)

    override fun classesIn(file: PsiFile) = (file as? KtFile)?.let(::kotlinClassesIn).orEmpty()
    override fun hasOnlyClasses(file: PsiFile) = (file as? KtFile)?.declarations.orEmpty().all { it is KtClassOrObject }
    override fun packageOf(file: PsiFile) = (file as? KtFile)?.packageFqName?.asString().orEmpty()
    override fun layerOf(file: PsiFile) = (file as? KtFile)?.kotlinLayer()

    override fun memberOf(declaration: PsiElement) = kotlinMemberOf(declaration)
    override fun enclosingMember(element: PsiElement) =
        generateSequence(kotlinSource(element) as PsiElement?) { it.parent }.firstNotNullOfOrNull(::kotlinMemberOf)

    override fun enclosingClass(element: PsiElement) = kotlinSource(element)?.let(::kotlinBoxAround)

    override fun outgoingFrom(member: CodeMember, inProject: (PsiElement) -> Boolean) = kotlinOutgoing(member, inProject)
    override fun findCallers(member: CodeMember, scope: GlobalSearchScope, limit: Int, inProject: (PsiElement) -> Boolean) =
        findKotlinCallers(member, scope, limit, inProject)

    override fun findImplementations(member: CodeMember, scope: GlobalSearchScope, limit: Int) = kotlinImplementations(member, scope, limit)

    override fun entryLabel(member: CodeMember) = kotlinEntryLabel(member)

    override fun reasonsInCode(member: CodeMember) = kotlinReasonsInCode(member)
    override fun reasonsInChange(old: CodeMember, new: CodeMember) = kotlinReasonsInChange(old, new)
    override fun reasonsInChange(old: CodeClass, new: CodeClass) = kotlinReasonsInChange(old, new)
}
