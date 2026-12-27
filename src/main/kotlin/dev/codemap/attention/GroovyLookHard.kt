package dev.codemap.attention

import com.intellij.openapi.progress.ProgressManager
import com.intellij.psi.PsiClass
import com.intellij.psi.PsiClassType
import com.intellij.psi.PsiElement
import com.intellij.psi.PsiModifierListOwner
import com.intellij.psi.PsiRecursiveElementWalkingVisitor
import com.intellij.psi.PsiVariable
import com.intellij.psi.util.PsiTreeUtil
import dev.codemap.analysis.CodeClass
import dev.codemap.analysis.CodeMember
import dev.codemap.analysis.GroovyClass
import dev.codemap.analysis.fullNamesOf
import dev.codemap.analysis.groovyNames
import dev.codemap.analysis.groovyText
import dev.codemap.analysis.tokensOf
import org.jetbrains.plugins.groovy.lang.psi.api.GrFunctionalExpression
import org.jetbrains.plugins.groovy.lang.psi.api.auxiliary.GrListOrMap
import org.jetbrains.plugins.groovy.lang.psi.api.statements.GrCatchClause
import org.jetbrains.plugins.groovy.lang.psi.api.statements.GrIfStatement
import org.jetbrains.plugins.groovy.lang.psi.api.statements.GrVariable
import org.jetbrains.plugins.groovy.lang.psi.api.statements.GrWhileStatement
import org.jetbrains.plugins.groovy.lang.psi.api.statements.branch.GrAssertStatement
import org.jetbrains.plugins.groovy.lang.psi.api.statements.branch.GrReturnStatement
import org.jetbrains.plugins.groovy.lang.psi.api.statements.branch.GrThrowStatement
import org.jetbrains.plugins.groovy.lang.psi.api.statements.expressions.GrBinaryExpression
import org.jetbrains.plugins.groovy.lang.psi.api.statements.expressions.GrConditionalExpression
import org.jetbrains.plugins.groovy.lang.psi.api.statements.expressions.GrExpression
import org.jetbrains.plugins.groovy.lang.psi.api.statements.expressions.GrMethodCall
import org.jetbrains.plugins.groovy.lang.psi.api.statements.expressions.GrNewExpression
import org.jetbrains.plugins.groovy.lang.psi.api.statements.expressions.GrParenthesizedExpression
import org.jetbrains.plugins.groovy.lang.psi.api.statements.expressions.GrReferenceExpression
import org.jetbrains.plugins.groovy.lang.psi.api.statements.expressions.literals.GrLiteral
import org.jetbrains.plugins.groovy.lang.psi.api.statements.typedef.GrTypeDefinition
import org.jetbrains.plugins.groovy.lang.psi.api.statements.typedef.members.GrMethod
import org.jetbrains.plugins.groovy.lang.psi.api.types.GrClassTypeElement

// The same rules as for Java, read from Groovy. Groovy's own ways to use files and start programs are added.

private val FILE_METHODS = Regex("(get|set)(Text|Bytes)|readLines|eachLine|eachFile.*|eachByte|splitEachLine|append|write|delete(Dir|OnExit)|(new|with)(Reader|Writer|PrintWriter|InputStream|OutputStream|WriterAppend).*|traverse")
private val FILE_PROPERTIES = setOf("text", "bytes")

/** The reasons found in the code of one member alone. Needs a read action. */
internal fun groovyReasonsInCode(member: CodeMember): List<String> {
    val reasons = mutableSetOf<String>()
    for (element in member.written) element.accept(object : PsiRecursiveElementWalkingVisitor() {
        override fun visitElement(element: PsiElement) {
            ProgressManager.checkCanceled()
            super.visitElement(element)
            when (element) {
                is GrLiteral, is GrBinaryExpression ->
                    if ((element.parent as? GrBinaryExpression)?.operationToken?.text != "+" && groovyText(element as GrExpression)?.let(WRITING_SQL::matches) == true) reasons += WRITES
                is GrCatchClause -> hiddenFailure(element)?.let { reasons += it }
                is GrNewExpression -> if (element.referenceElement?.groovyNames().orEmpty().any { it in FILE_STREAMS }) reasons += FILES
                is GrReferenceExpression -> if (element.parent !is GrMethodCall && element.referenceName in FILE_PROPERTIES && element.qualifierExpression?.let(::typesOf).orEmpty().any(::isFile)) reasons += FILES
                is GrMethodCall -> {
                    val invoked = element.invokedExpression as? GrReferenceExpression ?: return
                    val name = invoked.referenceName ?: return
                    // `"ls -l".execute()` and `["ls", "-l"].execute()`
                    if (name == "execute" && invoked.qualifierExpression.let { it is GrLiteral || it is GrListOrMap }) reasons += PROCESS
                    val possible = CALL_RULES.filter { it.reason !in reasons && it.method.matches(name) }
                    val files = FILES !in reasons && FILE_METHODS.matches(name)
                    if (possible.isEmpty() && !files) return
                    val types = receiverTypes(element, invoked)
                    possible.filter { rule -> types.any(rule.type::matches) }.forEach { reasons += it.reason }
                    if (files && types.any(::isFile)) reasons += FILES
                }
            }
        }
    })
    return ordered(reasons)
}

private fun isFile(type: String) = type == "java.io.File" || type == "java.nio.file.Path"

private fun hiddenFailure(clause: GrCatchClause): String? {
    val block = clause.body ?: return null
    val last = block.statements.lastOrNull() ?: return EMPTY_CATCH
    // What a closure returns or throws is not what the catch block does.
    fun <T : PsiElement> own(type: Class<T>) = PsiTreeUtil.findChildrenOfType(block, type)
        .filter { found -> PsiTreeUtil.getParentOfType(found, GrFunctionalExpression::class.java, GrTypeDefinition::class.java)?.let { PsiTreeUtil.isAncestor(block, it, true) } != true }
    fun isNull(value: PsiElement?) = value is GrLiteral && value.text == "null"
    // The last value of a method is what it returns.
    if (isNull(last) || own(GrReturnStatement::class.java).any { isNull(it.returnValue) }) return TO_NULL
    if (own(GrThrowStatement::class.java).isNotEmpty()) return null
    val caught = clause.parameter?.name
    val used = PsiTreeUtil.findChildrenOfType(block, GrReferenceExpression::class.java)
        .any { (it.qualifierExpression == null && it.referenceName == caught) || it.referenceName == "interrupt" }
    return if (used) null else SWALLOWED
}

/** Every type the called method may belong to, parents included. */
private fun receiverTypes(call: GrMethodCall, invoked: GrReferenceExpression): Set<String> {
    val types = mutableSetOf<String>()
    call.resolveMethod()?.containingClass?.let { addWithParents(it, types) }
    val receiver = invoked.qualifierExpression
    if (receiver != null) types += typesOf(receiver)
    else if (types.isEmpty()) PsiTreeUtil.getParentOfType(call, GrTypeDefinition::class.java)?.let { addWithParents(it, types) }
    return types
}

private fun typesOf(expression: GrExpression, depth: Int = 0): Set<String> {
    val types = mutableSetOf<String>()
    if (depth > 10) return types
    if (expression is GrParenthesizedExpression) return expression.operand?.let { typesOf(it, depth + 1) }.orEmpty()
    val target = (expression as? GrReferenceExpression)?.resolve()
    if (target is PsiClass) return types.also { addWithParents(target, it) }
    (expression.type as? PsiClassType)?.resolve()?.let { cls -> return types.also { addWithParents(cls, it) } }
    when (expression) {
        is GrReferenceExpression -> when (target) {
            is GrVariable -> (target.typeElementGroovy as? GrClassTypeElement)?.referenceElement?.let { types += it.groovyNames() }
                ?: target.initializerGroovy?.let { types += typesOf(it, depth + 1) }
            is PsiVariable -> types += target.type.canonicalText.substringBefore('<')
            else -> expression.referenceName?.takeIf { it.first().isUpperCase() }?.let { types += fullNamesOf(expression.text, expression.containingFile) }
        }
        is GrNewExpression -> expression.referenceElement?.let { types += it.groovyNames() }
        // With the library missing, all that is known about a chain of calls is what it starts from.
        is GrMethodCall -> (expression.invokedExpression as? GrReferenceExpression)?.qualifierExpression?.let { types += typesOf(it, depth + 1) }
    }
    return types
}

// Rules that compare two versions

/** The reasons found by comparing two versions of a member. */
internal fun groovyReasonsInChange(old: CodeMember, new: CodeMember): List<String> {
    val before = old.elements.singleOrNull() as? PsiModifierListOwner
    val after = new.elements.singleOrNull() as? PsiModifierListOwner
    val reasons = if (before != null && after != null) annotationReasons(before, after).toMutableList() else mutableListOf()
    val was = GroovyChecks.of(old)
    val now = GroovyChecks.of(new)
    if (now.validations < was.validations) reasons += VALIDATION
    if (now.conditions < was.conditions) reasons += CONDITION
    if (before is GrMethod && after is GrMethod && isPublic(before) && signature(before) != signature(after)) reasons += SIGNATURE
    return ordered(reasons)
}

internal fun groovyReasonsInChange(old: CodeClass, new: CodeClass): List<String> =
    if (old is GroovyClass && new is GroovyClass) ordered(annotationReasons(old.cls, new.cls)) else emptyList()

private fun signature(method: GrMethod): List<Any?> = listOf(
    method.hasModifierProperty("public"), method.hasModifierProperty("static"), method.name,
    method.typeParameterList?.let { tokensOf(it) }, method.returnTypeElementGroovy?.let { tokensOf(it) },
    method.parameters.map { listOf(it.isOptional, it.typeElementGroovy?.let { type -> tokensOf(type) }, it.ellipsisDots != null) },
    method.throwsList.referencedTypes.map { it.canonicalText }.toSet(),
)

/** The same as [Checks], for Groovy. */
private class GroovyChecks(val validations: Int, val conditions: Int) {
    companion object {
        fun of(member: CodeMember): GroovyChecks {
            val method = member.elements.singleOrNull() as? GrMethod
            var validations = method?.let { validationAnnotations(it) + it.parameters.sumOf(::validationAnnotations) } ?: 0
            var conditions = 0
            for (element in member.written) element.accept(object : PsiRecursiveElementWalkingVisitor() {
                override fun visitElement(element: PsiElement) {
                    super.visitElement(element)
                    when (element) {
                        is GrIfStatement ->
                            if (element.thenBranch?.let { PsiTreeUtil.findChildOfType(it, GrThrowStatement::class.java, false) } != null) validations += parts(element.condition)
                            else conditions += parts(element.condition)
                        is GrConditionalExpression -> conditions += parts(element.condition)
                        is GrWhileStatement -> conditions += parts(element.condition)
                        is GrAssertStatement -> validations++
                        is GrMethodCall -> {
                            val invoked = element.invokedExpression as? GrReferenceExpression ?: return
                            val on = (invoked.qualifierExpression as? GrReferenceExpression)?.referenceName
                            if (invoked.referenceName == "requireNonNull" || on == "Assert" || on == "Preconditions") validations++
                        }
                    }
                }
            })
            return GroovyChecks(validations, conditions)
        }

        private fun parts(condition: PsiElement?): Int = when {
            condition == null -> 0
            condition is GrParenthesizedExpression -> parts(condition.operand)
            condition is GrBinaryExpression && (condition.operationToken.text == "&&" || condition.operationToken.text == "||") -> parts(condition.leftOperand) + parts(condition.rightOperand)
            else -> 1
        }
    }
}
