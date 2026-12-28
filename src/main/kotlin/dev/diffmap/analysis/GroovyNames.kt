package dev.diffmap.analysis

import com.intellij.psi.PsiClass
import com.intellij.psi.PsiField
import org.jetbrains.plugins.groovy.lang.psi.api.statements.GrField
import org.jetbrains.plugins.groovy.lang.psi.api.statements.expressions.GrBinaryExpression
import org.jetbrains.plugins.groovy.lang.psi.api.statements.expressions.GrExpression
import org.jetbrains.plugins.groovy.lang.psi.api.statements.expressions.GrReferenceExpression
import org.jetbrains.plugins.groovy.lang.psi.api.statements.expressions.literals.GrLiteral
import org.jetbrains.plugins.groovy.lang.psi.api.statements.expressions.literals.GrString
import org.jetbrains.plugins.groovy.lang.psi.api.types.GrCodeReferenceElement

/** The full name of a type, or the possible ones when its library is missing. */
internal fun GrCodeReferenceElement.groovyNames(): Set<String> =
    (resolve() as? PsiClass)?.qualifiedName?.let(::setOf) ?: fullNamesOf(text.substringBefore('<').filterNot { it.isWhitespace() }, containingFile)

/** The text an expression stands for. What is only known when the code runs is left out of it. */
internal fun groovyText(expression: GrExpression, depth: Int = 0): String? = when {
    depth > 10 -> null
    expression is GrString -> expression.textParts.joinToString("")
    expression is GrLiteral -> expression.value as? String
    expression is GrBinaryExpression && expression.operationToken.text == "+" -> {
        val left = groovyText(expression.leftOperand, depth + 1)
        val right = expression.rightOperand?.let { groovyText(it, depth + 1) }
        if (left == null) null else left + right.orEmpty()
    }
    expression is GrReferenceExpression -> when (val field = expression.resolve()) {
        is GrField -> field.takeIf { it.hasModifierProperty("final") }?.initializerGroovy?.let { groovyText(it, depth + 1) }
        is PsiField -> field.takeIf { it.hasModifierProperty("final") }?.initializer?.let { constantText(it) }
        else -> null
    }
    else -> null
}
