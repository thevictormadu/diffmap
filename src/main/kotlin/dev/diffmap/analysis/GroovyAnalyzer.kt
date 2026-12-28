package dev.diffmap.analysis

import com.intellij.openapi.project.Project
import com.intellij.psi.PsiAnnotation
import com.intellij.psi.PsiClass
import com.intellij.psi.PsiElement
import com.intellij.psi.PsiFile
import com.intellij.psi.PsiFileFactory
import com.intellij.psi.PsiMethod
import com.intellij.psi.search.GlobalSearchScope
import dev.diffmap.attention.groovyReasonsInChange
import dev.diffmap.attention.groovyReasonsInCode
import dev.diffmap.flow.groovyEntryLabel
import org.jetbrains.plugins.groovy.GroovyLanguage
import org.jetbrains.plugins.groovy.lang.psi.GroovyFile
import org.jetbrains.plugins.groovy.lang.psi.api.auxiliary.modifiers.annotation.GrAnnotation
import org.jetbrains.plugins.groovy.lang.psi.api.auxiliary.modifiers.annotation.GrAnnotationArrayInitializer
import org.jetbrains.plugins.groovy.lang.psi.api.auxiliary.GrListOrMap
import org.jetbrains.plugins.groovy.lang.psi.api.statements.GrField
import org.jetbrains.plugins.groovy.lang.psi.api.statements.expressions.GrExpression
import org.jetbrains.plugins.groovy.lang.psi.api.statements.typedef.GrTypeDefinition
import org.jetbrains.plugins.groovy.lang.psi.api.statements.typedef.members.GrMethod

/**
 * Reads Groovy through its syntax tree and the IDE's ordinary references. The IDE gives Groovy the same kind of classes,
 * methods and annotations as Java, so the rules that only look at those are shared.
 */
internal class GroovyAnalyzer : LanguageAnalyzer, SharesJavaModel {
    override val name get() = "Groovy"

    /** Not build scripts, which end in `.gradle`. */
    override fun handles(path: String) = path.endsWith(".groovy")

    override fun parse(project: Project, text: String, path: String): PsiFile =
        PsiFileFactory.getInstance(project).createFileFromText("Version.groovy", GroovyLanguage, text, false, false)

    override fun classesIn(file: PsiFile) = (file as? GroovyFile)?.let(::groovyClassesIn).orEmpty()
    override fun hasOnlyClasses(file: PsiFile) = (file as? GroovyFile)?.isScript == false
    override fun packageOf(file: PsiFile) = (file as? GroovyFile)?.packageName.orEmpty()
    override fun layerOf(file: PsiFile) = (file as? GroovyFile)?.springLayer()

    override fun memberOf(declaration: PsiElement) = groovyMemberOf(declaration)

    /** Closures and anonymous classes belong to the member that contains them. */
    override fun enclosingMember(element: PsiElement) = generateSequence(element) { it.parent }.firstNotNullOfOrNull(::groovyMemberOf)
    override fun enclosingClass(element: PsiElement) = groovyBoxAround(element)

    override fun outgoingFrom(member: CodeMember, inProject: (PsiElement) -> Boolean) = groovyOutgoing(member, ofOwner(inProject))

    override fun findCallers(member: CodeMember, scope: GlobalSearchScope, limit: Int, inProject: (PsiElement) -> Boolean) =
        findCallers(member.elements.flatMap(::seenByCallers), scope, limit, ofOwner(inProject))

    override fun findCallersTogether(
        members: List<CodeMember>, project: Project, scope: GlobalSearchScope, limit: Int, inProject: (PsiElement) -> Boolean,
    ): List<CallerSearch>? {
        val methods = members.map { it.elements.flatMap(::seenByCallers).singleOrNull() as? PsiMethod ?: return null }
        return findCallersTogether(methods, project, scope, limit, ofOwner(inProject))
    }

    /** A method with optional parameters is several methods to its callers, and a property is also its getter and setter. */
    private fun seenByCallers(element: PsiElement): List<PsiElement> = when (element) {
        is GrMethod -> element.reflectedMethods.toList().ifEmpty { listOf(element) }
        is GrField -> listOf(element) + element.getters + listOfNotNull(element.setter)
        else -> listOf(element)
    }

    override fun findImplementations(member: CodeMember, scope: GlobalSearchScope, limit: Int) = javaImplementations(member, scope, limit)

    override fun entryLabel(member: CodeMember) = groovyEntryLabel(member)

    override fun reasonsInCode(member: CodeMember) = groovyReasonsInCode(member)
    override fun reasonsInChange(old: CodeMember, new: CodeMember) = groovyReasonsInChange(old, new)
    override fun reasonsInChange(old: CodeClass, new: CodeClass) = groovyReasonsInChange(old, new)

    override fun importsOf(file: PsiFile): Imports? {
        val groovy = file as? GroovyFile ?: return null
        val (all, single) = groovy.importStatements.filter { !it.isStatic && it.importFqn != null }.partition { it.isOnDemand }
        return Imports(
            groovy.packageName, single.associate { (it.importedName ?: it.importFqn!!.substringAfterLast('.')) to it.importFqn!! },
            all.map { it.importFqn!! } + IMPORTED_ANYWAY, groovy.typeDefinitions.mapNotNull { it.name }.toSet(),
        )
    }

    override fun nameOf(annotation: PsiAnnotation) = (annotation as? GrAnnotation)?.classReference?.text

    override fun texts(value: PsiElement): List<String> = when (value) {
        is GrAnnotationArrayInitializer -> value.initializers.map(::textOf)
        is GrListOrMap -> value.initializers.map(::textOf)
        else -> listOf(textOf(value))
    }

    private fun textOf(value: PsiElement) = (value as? GrExpression)?.let(::groovyText) ?: value.text

    override fun parentsOf(cls: PsiClass): List<Pair<PsiClass?, Set<String>>> {
        val definition = cls as? GrTypeDefinition ?: return emptyList()
        return (definition.extendsClause?.referenceElementsGroovy.orEmpty().toList() + definition.implementsClause?.referenceElementsGroovy.orEmpty())
            .map { parent -> (parent.resolve() as? PsiClass).let { it to if (it == null) parent.groovyNames() else emptySet() } }
    }
}

/** What Groovy imports without being asked. */
private val IMPORTED_ANYWAY = listOf("java.lang", "java.util", "java.io", "java.net", "groovy.lang", "groovy.util")
