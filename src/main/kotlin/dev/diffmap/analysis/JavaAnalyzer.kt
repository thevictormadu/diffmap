package dev.diffmap.analysis

import com.intellij.lang.java.JavaLanguage
import com.intellij.openapi.project.Project
import com.intellij.psi.PsiClass
import com.intellij.psi.PsiElement
import com.intellij.psi.PsiFile
import com.intellij.psi.PsiFileFactory
import com.intellij.psi.PsiJavaFile
import com.intellij.psi.PsiMember
import com.intellij.psi.PsiMethod
import com.intellij.psi.search.GlobalSearchScope
import com.intellij.psi.util.PsiTreeUtil
import dev.diffmap.flow.entryLabel

/** Reads Java through IntelliJ's own Java model. */
internal class JavaAnalyzer : LanguageAnalyzer {
    override val name get() = "Java"

    override fun handles(path: String) = path.endsWith(".java")

    override fun parse(project: Project, text: String, path: String): PsiFile =
        PsiFileFactory.getInstance(project).createFileFromText("Version.java", JavaLanguage.INSTANCE, text, false, false)

    override fun classesIn(file: PsiFile) = (file as? PsiJavaFile)?.let(::classesIn).orEmpty().map(::JavaClass)
    override fun hasOnlyClasses(file: PsiFile) = (file as? PsiJavaFile)?.classes.orEmpty().all { it.qualifiedName != null }
    override fun packageOf(file: PsiFile) = (file as? PsiJavaFile)?.packageName.orEmpty()
    override fun layerOf(file: PsiFile) = (file as? PsiJavaFile)?.springLayer()

    override fun memberOf(declaration: PsiElement) = javaMemberOf(declaration)

    /** Lambdas, anonymous classes and local classes belong to the member that contains them. */
    override fun enclosingMember(element: PsiElement) =
        generateSequence(element) { it.parent }
            .filter { it is PsiMember && it !is PsiClass && it.containingClass?.qualifiedName != null }
            .firstOrNull()?.let(::javaMemberOf)

    override fun enclosingClass(element: PsiElement) =
        generateSequence(PsiTreeUtil.getParentOfType(element, PsiClass::class.java, false)) { it.containingClass }
            .firstOrNull { it.qualifiedName != null }?.let(::JavaClass)

    override fun outgoingFrom(member: CodeMember, inProject: (PsiElement) -> Boolean) = javaOutgoing(member, ofOwner(inProject))

    override fun findCallers(member: CodeMember, scope: GlobalSearchScope, limit: Int, inProject: (PsiElement) -> Boolean) =
        dev.diffmap.analysis.findCallers(member, scope, limit, ofOwner(inProject))

    override fun findCallersTogether(
        members: List<CodeMember>, project: Project, scope: GlobalSearchScope, limit: Int, inProject: (PsiElement) -> Boolean,
    ): List<CallerSearch>? {
        val methods = members.map { it.elements.singleOrNull() as? PsiMethod ?: return null }
        return findCallersTogether(methods, project, scope, limit, ofOwner(inProject))
    }

    override fun findImplementations(member: CodeMember, scope: GlobalSearchScope, limit: Int) = javaImplementations(member, scope, limit)

    override fun entryLabel(member: CodeMember) = (member.elements.first() as? PsiMethod)?.let(::entryLabel)

    override fun reasonsInCode(member: CodeMember) = dev.diffmap.attention.reasonsInCode(member)
    override fun reasonsInChange(old: CodeMember, new: CodeMember) = dev.diffmap.attention.reasonsInChange(old, new)
    override fun reasonsInChange(old: CodeClass, new: CodeClass) =
        dev.diffmap.attention.reasonsInChange((old as JavaClass).cls, (new as JavaClass).cls)
}

/** Generated members are not always in a file themselves, but the class around them is. */
internal fun ofOwner(inProject: (PsiElement) -> Boolean): (PsiElement) -> Boolean =
    { element -> inProject(generateSequence(element) { (it as? PsiMember)?.containingClass }.last()) }

/** Finds what differs between two versions of a file. */
internal fun compareJava(old: PsiJavaFile?, new: PsiJavaFile?): Comparison<CodeMember> {
    val java = JavaAnalyzer()
    return compare(old?.let { java.classesIn(it as PsiFile) }.orEmpty(), new?.let { java.classesIn(it as PsiFile) }.orEmpty(), java)
}
