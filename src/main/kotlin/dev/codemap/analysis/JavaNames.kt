package dev.codemap.analysis

import com.intellij.psi.JavaPsiFacade
import com.intellij.psi.JavaTokenType
import com.intellij.psi.PsiAnnotation
import com.intellij.psi.PsiArrayInitializerMemberValue
import com.intellij.psi.PsiClass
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

internal fun PsiJavaCodeReferenceElement.fullNames(): Set<String> {
    (resolve() as? PsiClass)?.qualifiedName?.let { return setOf(it) }
    val written = generateSequence(this) { it.qualifier as? PsiJavaCodeReferenceElement }.mapNotNull { it.referenceName }.toList().reversed()
    return fullNamesOf(written.joinToString("."), containingFile)
}

internal fun fullNamesOf(written: String, file: PsiFile?): Set<String> {
    val head = written.substringBefore('.')
    if (head.firstOrNull()?.isUpperCase() != true) return setOf(written)
    val rest = written.removePrefix(head)
    val java = file as? PsiJavaFile ?: return setOf(written)
    val imports = java.importList?.importStatements.orEmpty()
    imports.firstOrNull { !it.isOnDemand && it.qualifiedName?.substringAfterLast('.') == head }?.let { return setOf(it.qualifiedName + rest) }
    if (java.classes.any { it.name == head }) return setOf(listOf(java.packageName, written).filter { it.isNotEmpty() }.joinToString("."))
    return imports.filter { it.isOnDemand }.map { "${it.qualifiedName}.$written" }.toSet() + "java.lang.$written"
}

internal fun PsiModifierListOwner.annotations(names: Set<String>): List<PsiAnnotation> =
    modifierList?.annotations.orEmpty().filter { annotation -> annotation.nameReferenceElement?.fullNames().orEmpty().any { it in names } }

/** The values written for an attribute, with constants worked out where that is possible. */
internal fun PsiAnnotation.texts(attribute: String): List<String> {
    val value = findDeclaredAttributeValue(attribute) ?: return emptyList()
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
internal fun PsiJavaFile.springLayer(): String? = classes.firstNotNullOfOrNull { cls ->
    LAYERS.entries.firstOrNull { (_, names) -> cls.annotations(names).isNotEmpty() }?.key
}
