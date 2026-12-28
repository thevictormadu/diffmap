package dev.diffmap.analysis

import com.intellij.psi.PsiElement
import com.intellij.psi.PsiField
import com.intellij.psi.PsiPolyVariantReference
import org.jetbrains.kotlin.lexer.KtTokens
import org.jetbrains.kotlin.psi.KtAnnotated
import org.jetbrains.kotlin.psi.KtAnnotationEntry
import org.jetbrains.kotlin.psi.KtBinaryExpression
import org.jetbrains.kotlin.psi.KtCallExpression
import org.jetbrains.kotlin.psi.KtClassOrObject
import org.jetbrains.kotlin.psi.KtCollectionLiteralExpression
import org.jetbrains.kotlin.psi.KtDotQualifiedExpression
import org.jetbrains.kotlin.psi.KtElement
import org.jetbrains.kotlin.psi.KtEscapeStringTemplateEntry
import org.jetbrains.kotlin.psi.KtExpression
import org.jetbrains.kotlin.psi.KtFile
import org.jetbrains.kotlin.psi.KtNameReferenceExpression
import org.jetbrains.kotlin.psi.KtParenthesizedExpression
import org.jetbrains.kotlin.psi.KtProperty
import org.jetbrains.kotlin.psi.KtStringTemplateExpression
import org.jetbrains.kotlin.psi.KtTypeReference

/** Everything a reference may lead to. */
internal fun KtElement.targets(): List<PsiElement> = references.flatMap { reference ->
    if (reference is PsiPolyVariantReference) reference.multiResolve(false).mapNotNull { it.element } else listOfNotNull(reference.resolve())
}.distinct()

/** The possible full names of a type, read from the imports, so that it also works in a version held as text. */
internal fun kotlinNames(written: String, file: KtFile): Set<String> {
    val name = written.substringBefore('<').trim().removeSuffix("?")
    val head = name.substringBefore('.')
    if (head.firstOrNull()?.isUpperCase() != true) return setOf(name)
    val rest = name.removePrefix(head)
    val imports = file.importDirectives.mapNotNull { directive -> directive.importedFqName?.let { directive to it.asString() } }
    imports.firstOrNull { (directive, full) -> !directive.isAllUnder && (directive.aliasName ?: full.substringAfterLast('.')) == head }?.let { return setOf(it.second + rest) }
    val here = listOf(file.packageFqName.asString(), name).filter { it.isNotEmpty() }.joinToString(".")
    if (file.declarations.any { it is KtClassOrObject && it.name == head }) return setOf(here)
    return imports.filter { it.first.isAllUnder }.map { "${it.second}.$name" }.toSet() + here + "java.lang.$name" + "kotlin.$name"
}

internal fun KtTypeReference.names() = kotlinNames(text, containingFile as KtFile)

internal fun KtAnnotated.kotlinAnnotations(names: Set<String>): List<KtAnnotationEntry> =
    annotationEntries.filter { entry -> entry.typeReference?.names().orEmpty().any { it in names } }

/** The values written for an attribute, with constants worked out where that is possible. */
internal fun KtAnnotationEntry.texts(attribute: String): List<String> = valueArguments
    .filter { (it.getArgumentName()?.asName?.asString() ?: "value") == attribute }
    .flatMap { argument ->
        when (val value = argument.getArgumentExpression()) {
            null -> emptyList()
            is KtCollectionLiteralExpression -> value.innerExpressions
            is KtCallExpression -> value.valueArguments.mapNotNull { it.getArgumentExpression() }
            else -> listOf(value)
        }
    }.map { kotlinText(it) ?: it.text }

/** The text an expression stands for. What cannot be known is written as `?`. Null when it holds no text. */
internal fun kotlinText(expression: KtExpression?, depth: Int = 0): String? = when {
    depth > 10 -> null
    expression is KtStringTemplateExpression -> expression.entries.joinToString("") { entry ->
        entry.expression?.let { kotlinText(it, depth + 1) ?: "?" } ?: (entry as? KtEscapeStringTemplateEntry)?.unescapedValue ?: entry.text
    }
    expression is KtParenthesizedExpression -> kotlinText(expression.expression, depth + 1)
    expression is KtBinaryExpression && expression.operationToken == KtTokens.PLUS -> {
        val left = kotlinText(expression.left, depth + 1)
        val right = kotlinText(expression.right, depth + 1)
        if (left == null && right == null) null else (left ?: "?") + (right ?: "?")
    }
    expression is KtDotQualifiedExpression -> (expression.selectorExpression as? KtNameReferenceExpression)?.let { kotlinText(it, depth + 1) }
    expression is KtNameReferenceExpression -> when (val target = expression.targets().singleOrNull()) {
        is KtProperty -> target.takeIf { !it.isVar && it.getter == null }?.initializer?.let { kotlinText(it, depth + 1) }
        is PsiField -> target.takeIf { it.hasModifierProperty("final") }?.initializer?.let { constantText(it, depth + 1) }
        else -> null
    }
    else -> null
}

internal fun KtFile.kotlinLayer(): String? = declarations.filterIsInstance<KtClassOrObject>().firstNotNullOfOrNull { cls ->
    LAYERS.entries.firstOrNull { (_, names) -> cls.kotlinAnnotations(names).isNotEmpty() }?.key
}
