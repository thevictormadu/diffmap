package dev.diffmap.analysis

import com.intellij.psi.JavaPsiFacade
import com.intellij.psi.JavaTokenType
import com.intellij.psi.PsiAnnotation
import com.intellij.psi.PsiArrayInitializerMemberValue
import com.intellij.psi.PsiClass
import com.intellij.psi.PsiClassOwner
import com.intellij.psi.PsiElement
import com.intellij.psi.PsiExpression
import com.intellij.psi.PsiField
import com.intellij.psi.PsiFile
import com.intellij.psi.PsiJavaCodeReferenceElement
import com.intellij.psi.PsiJavaFile
import com.intellij.psi.PsiModifierListOwner
import com.intellij.psi.PsiPolyadicExpression
import com.intellij.psi.PsiReferenceExpression

/*
 * Full names of types, read from the imports when the type itself cannot be found. That is the case in an old
 * version held as text, and when a library is missing. A star import gives one possible name for each package.
 */

/**
 * What a language has to add when its classes and annotations are the same objects as Java's in the IDE, so that the rules
 * for Java can read them too.
 */
internal interface SharesJavaModel {
    fun importsOf(file: PsiFile): Imports?

    /** The name of an annotation as written. */
    fun nameOf(annotation: PsiAnnotation): String?

    /** The values written in an annotation, one for each part of a list. */
    fun texts(value: PsiElement): List<String>

    /** The parents of a class, each found or by its possible names. */
    fun parentsOf(cls: PsiClass): List<Pair<PsiClass?, Set<String>>>
}

/** [named] goes from the name used in the file to the full one. [declared] holds the classes of the file itself. */
internal class Imports(val packageName: String, val named: Map<String, String>, val packages: List<String>, val declared: Set<String>)

private fun sharing(element: PsiElement) = languageOf(element) as? SharesJavaModel

private fun importsOf(file: PsiFile?): Imports? {
    val java = file as? PsiJavaFile ?: return file?.let { sharing(it)?.importsOf(it) }
    val (all, single) = java.importList?.importStatements.orEmpty().filter { it.qualifiedName != null }.partition { it.isOnDemand }
    return Imports(
        java.packageName, single.reversed().associate { it.qualifiedName!!.substringAfterLast('.') to it.qualifiedName!! },
        all.map { it.qualifiedName!! } + "java.lang", java.classes.mapNotNull { it.name }.toSet(),
    )
}

/** [file] is where it is written. It cannot say so itself while the IDE has only the outline of that file. */
internal fun PsiJavaCodeReferenceElement.fullNames(file: PsiFile?): Set<String> {
    (resolve() as? PsiClass)?.qualifiedName?.let { return setOf(it) }
    val written = generateSequence(this) { it.qualifier as? PsiJavaCodeReferenceElement }.mapNotNull { it.referenceName }.toList().reversed()
    return fullNamesOf(written.joinToString("."), file)
}

internal fun fullNamesOf(written: String, file: PsiFile?): Set<String> {
    val head = written.substringBefore('.')
    if (head.firstOrNull()?.isUpperCase() != true) return setOf(written)
    val rest = written.removePrefix(head)
    val imports = importsOf(file) ?: return setOf(written)
    imports.named[head]?.let { return setOf(it + rest) }
    if (head in imports.declared) return setOf(listOf(imports.packageName, written).filter { it.isNotEmpty() }.joinToString("."))
    return imports.packages.map { "$it.$written" }.toSet()
}

internal fun PsiAnnotation.fullNames(): Set<String> =
    sharing(this)?.nameOf(this)?.let { name -> qualifiedName?.takeIf { '.' in it }?.let(::setOf) ?: fullNamesOf(name, containingFile) }
        ?: nameReferenceElement?.fullNames(containingFile).orEmpty()

/** The parents of a class, each found or by its possible names. */
internal fun parentsOf(cls: PsiClass): List<Pair<PsiClass?, Set<String>>> = sharing(cls)?.parentsOf(cls)
    ?: (cls.extendsList?.referenceElements.orEmpty().toList() + cls.implementsList?.referenceElements.orEmpty()).map { parent ->
        val found = parent.resolve() as? PsiClass
        found to if (found == null) parent.fullNames(cls.containingFile) else emptySet()
    }

internal fun PsiModifierListOwner.annotations(names: Set<String>): List<PsiAnnotation> =
    modifierList?.annotations.orEmpty().filter { annotation -> annotation.fullNames().any { it in names } }

/** The values written for an attribute, with constants worked out where that is possible. */
internal fun PsiAnnotation.texts(attribute: String): List<String> {
    val value = findDeclaredAttributeValue(attribute) ?: return emptyList()
    sharing(this)?.let { return it.texts(value) }
    val parts: List<PsiElement> = if (value is PsiArrayInitializerMemberValue) value.initializers.toList() else listOf(value)
    return parts.map { (it as? PsiExpression)?.let(::constantText) ?: it.text }
}

/** Joined strings are also put together by hand, because the IDE cannot when the JDK is missing. */
internal fun constantText(expression: PsiExpression, depth: Int = 0): String? =
    JavaPsiFacade.getInstance(expression.project).constantEvaluationHelper.computeConstantExpression(expression) as? String ?: when {
        depth > 10 -> null
        expression is PsiPolyadicExpression && expression.operationTokenType == JavaTokenType.PLUS ->
            expression.operands.map { constantText(it, depth + 1) ?: return null }.joinToString("")
        expression is PsiReferenceExpression ->
            (expression.resolve() as? PsiField)?.takeIf { it.hasModifierProperty("final") }?.initializer?.let { constantText(it, depth + 1) }
        else -> null
    }

private const val STEREOTYPE = "org.springframework.stereotype"
internal val LAYERS = linkedMapOf(
    "Controller" to setOf("$STEREOTYPE.Controller", "org.springframework.web.bind.annotation.RestController"),
    "Service" to setOf("$STEREOTYPE.Service"),
    "Repository" to setOf("$STEREOTYPE.Repository"),
)

/** The layer a Spring annotation in this file names. Null when none does, because the layer is never guessed. */
internal fun PsiClassOwner.springLayer(): String? = classes.firstNotNullOfOrNull { cls ->
    LAYERS.entries.firstOrNull { (_, names) -> cls.annotations(names).isNotEmpty() }?.key
}
