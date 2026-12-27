package dev.codemap.attention

import com.intellij.openapi.progress.ProgressManager
import com.intellij.psi.PsiClass
import com.intellij.psi.PsiClassType
import com.intellij.psi.PsiElement
import com.intellij.psi.PsiMethod
import com.intellij.psi.PsiRecursiveElementWalkingVisitor
import com.intellij.psi.PsiVariable
import com.intellij.psi.util.PsiTreeUtil
import dev.codemap.analysis.CodeClass
import dev.codemap.analysis.CodeMember
import dev.codemap.analysis.KotlinClass
import dev.codemap.analysis.kotlinAnnotations
import dev.codemap.analysis.kotlinNames
import dev.codemap.analysis.kotlinText
import dev.codemap.analysis.names
import dev.codemap.analysis.targets
import dev.codemap.analysis.tokensOf
import dev.codemap.flow.kotlinWebMapping
import org.jetbrains.kotlin.lexer.KtTokens
import org.jetbrains.kotlin.psi.KtAnnotated
import org.jetbrains.kotlin.psi.KtBinaryExpression
import org.jetbrains.kotlin.psi.KtBlockExpression
import org.jetbrains.kotlin.psi.KtCallExpression
import org.jetbrains.kotlin.psi.KtCallableDeclaration
import org.jetbrains.kotlin.psi.KtCatchClause
import org.jetbrains.kotlin.psi.KtClassOrObject
import org.jetbrains.kotlin.psi.KtConstantExpression
import org.jetbrains.kotlin.psi.KtDeclaration
import org.jetbrains.kotlin.psi.KtExpression
import org.jetbrains.kotlin.psi.KtFile
import org.jetbrains.kotlin.psi.KtFunction
import org.jetbrains.kotlin.psi.KtIfExpression
import org.jetbrains.kotlin.psi.KtModifierListOwner
import org.jetbrains.kotlin.psi.KtNameReferenceExpression
import org.jetbrains.kotlin.psi.KtNamedFunction
import org.jetbrains.kotlin.psi.KtParenthesizedExpression
import org.jetbrains.kotlin.psi.KtProperty
import org.jetbrains.kotlin.psi.KtQualifiedExpression
import org.jetbrains.kotlin.psi.KtReturnExpression
import org.jetbrains.kotlin.psi.KtStringTemplateExpression
import org.jetbrains.kotlin.psi.KtThisExpression
import org.jetbrains.kotlin.psi.KtThrowExpression
import org.jetbrains.kotlin.psi.KtTypeReference
import org.jetbrains.kotlin.psi.KtUserType
import org.jetbrains.kotlin.psi.KtWhileExpressionBase

// The same rules as for Java, read from Kotlin. Kotlin's own ways to use files, and to check a value, are added.

private val FILE_FUNCTIONS = Regex("(read|write|append)(Text|Lines|Bytes)|forEachLine|useLines|copyTo|copyRecursively|deleteRecursively|(input|output)Stream|(buffered)?(Reader|Writer|reader|writer)|print(W|w)riter")
private val CHECK_FUNCTIONS = setOf("require", "requireNotNull", "check", "checkNotNull", "assert", "requireNonNull")

/** The reasons found in the code of one member alone. Needs a read action. */
internal fun kotlinReasonsInCode(member: CodeMember): List<String> {
    val reasons = mutableSetOf<String>()
    fun sql(expression: KtExpression) {
        if (kotlinText(expression)?.let(WRITING_SQL::matches) == true) reasons += WRITES
    }
    for (element in member.elements) element.accept(object : PsiRecursiveElementWalkingVisitor() {
        override fun visitElement(element: PsiElement) {
            ProgressManager.checkCanceled()
            super.visitElement(element)
            when (element) {
                is KtStringTemplateExpression -> sql(element)
                is KtBinaryExpression -> if (element.operationToken == KtTokens.PLUS && (element.parent as? KtBinaryExpression)?.operationToken != KtTokens.PLUS) sql(element)
                is KtCatchClause -> hiddenFailure(element)?.let { reasons += it }
                is KtCallExpression -> {
                    val name = (element.calleeExpression as? KtNameReferenceExpression)?.getReferencedName() ?: return
                    if (name.first().isUpperCase() && kotlinNames(name, element.containingFile as KtFile).any { it in FILE_STREAMS }) reasons += FILES
                    val possible = CALL_RULES.filter { it.reason !in reasons && it.method.matches(name) }
                    val files = FILES !in reasons && FILE_FUNCTIONS.matches(name)
                    if (possible.isEmpty() && !files) return
                    val types = receiverTypes(element)
                    possible.filter { rule -> types.any(rule.type::matches) }.forEach { reasons += it.reason }
                    if (files && types.any { it == "java.io.File" || it == "java.nio.file.Path" }) reasons += FILES
                }
            }
        }
    })
    return ordered(reasons)
}

private fun hiddenFailure(clause: KtCatchClause): String? {
    val block = clause.catchBody as? KtBlockExpression ?: return null
    val last = block.statements.lastOrNull() ?: return EMPTY_CATCH
    // What a lambda returns or throws is not what the catch block does.
    fun <T : PsiElement> own(type: Class<T>) = PsiTreeUtil.findChildrenOfType(block, type)
        .filter { found -> PsiTreeUtil.getParentOfType(found, KtFunction::class.java, KtClassOrObject::class.java)?.let { PsiTreeUtil.isAncestor(block, it, true) } != true }
    fun isNull(value: KtExpression?) = value is KtConstantExpression && value.text == "null"
    if (isNull(last) || own(KtReturnExpression::class.java).any { isNull(it.returnedExpression) }) return TO_NULL
    if (own(KtThrowExpression::class.java).isNotEmpty() || own(KtCallExpression::class.java).any { it.calleeExpression?.text == "error" }) return null
    val caught = clause.catchParameter?.name
    val used = PsiTreeUtil.findChildrenOfType(block, KtNameReferenceExpression::class.java).any { it.getReferencedName() == caught || it.getReferencedName() == "interrupt" }
    return if (used) null else SWALLOWED
}

/** Every type the called function may belong to, parents included. */
private fun receiverTypes(call: KtCallExpression): Set<String> {
    val types = mutableSetOf<String>()
    when (val target = (call.calleeExpression as? KtNameReferenceExpression)?.targets()?.singleOrNull()) {
        is PsiMethod -> target.containingClass?.let { addWithParents(it, types) }
        is KtNamedFunction -> {
            target.receiverTypeReference?.let { addType(it, types) }
            PsiTreeUtil.getParentOfType(target, KtClassOrObject::class.java)?.let { addWithParents(it, types) }
        }
    }
    val receiver = (call.parent as? KtQualifiedExpression)?.takeIf { it.selectorExpression == call }?.receiverExpression
    if (receiver != null) addTypesOf(receiver, types, 0)
    else if (types.isEmpty()) PsiTreeUtil.getParentOfType(call, KtClassOrObject::class.java)?.let { addWithParents(it, types) }
    return types
}

private fun addTypesOf(expression: KtExpression, to: MutableSet<String>, depth: Int) {
    if (depth > 10) return
    when (expression) {
        is KtParenthesizedExpression -> expression.expression?.let { addTypesOf(it, to, depth + 1) }
        is KtThisExpression -> PsiTreeUtil.getParentOfType(expression, KtClassOrObject::class.java)?.let { addWithParents(it, to) }
        is KtNameReferenceExpression -> addTypeOfTarget(expression, to, depth)
        is KtQualifiedExpression -> {
            val before = to.size
            expression.selectorExpression?.let { addTypesOf(it, to, depth + 1) }
            // A class written with its package, when its library is missing.
            if (to.size == before && expression.selectorExpression is KtNameReferenceExpression) to += expression.text
        }
        is KtCallExpression -> (expression.calleeExpression as? KtNameReferenceExpression)?.let { callee ->
            val before = to.size
            addTypeOfTarget(callee, to, depth)
            // With the library missing, all that is known about a chain of calls is what it starts from.
            if (to.size == before) (expression.parent as? KtQualifiedExpression)?.takeIf { it.selectorExpression == expression }?.let { addTypesOf(it.receiverExpression, to, depth + 1) }
        }
        else -> Unit
    }
}

private fun addTypeOfTarget(name: KtNameReferenceExpression, to: MutableSet<String>, depth: Int) {
    when (val target = name.targets().firstOrNull()) {
        is PsiClass -> addWithParents(target, to)
        is KtClassOrObject -> addWithParents(target, to)
        is PsiMethod -> if (target.isConstructor) target.containingClass?.let { addWithParents(it, to) } else (target.returnType as? PsiClassType)?.let { addType(it, to) }
        is PsiVariable -> (target.type as? PsiClassType)?.let { addType(it, to) }
        is KtFunction -> if (target is KtNamedFunction) target.typeReference?.let { addType(it, to) } else PsiTreeUtil.getParentOfType(target, KtClassOrObject::class.java)?.let { addWithParents(it, to) }
        is KtCallableDeclaration -> target.typeReference?.let { addType(it, to) } ?: (target as? KtProperty)?.initializer?.let { addTypesOf(it, to, depth + 1) }
        else -> if (name.getReferencedName().first().isUpperCase()) to += kotlinNames(name.getReferencedName(), name.containingFile as KtFile)
    }
}

private fun addType(type: PsiClassType, to: MutableSet<String>) {
    type.resolve()?.let { addWithParents(it, to) } ?: to.add(type.rawType().canonicalText)
}

private fun addType(type: KtTypeReference, to: MutableSet<String>) {
    when (val target = (type.typeElement?.let { PsiTreeUtil.findChildOfType(it, KtUserType::class.java, false) })?.referenceExpression?.targets()?.firstOrNull()) {
        is PsiClass -> addWithParents(target, to)
        is KtClassOrObject -> addWithParents(target, to)
        else -> to += type.names()
    }
}

private fun addWithParents(cls: KtClassOrObject, to: MutableSet<String>) {
    if (cls.fqName?.asString()?.let(to::add) == false) return
    cls.superTypeListEntries.forEach { entry -> entry.typeReference?.let { addType(it, to) } }
}

// Rules that compare two versions

/** The reasons found by comparing two versions of a member. */
internal fun kotlinReasonsInChange(old: CodeMember, new: CodeMember): List<String> {
    val before = old.elements.singleOrNull() as? KtDeclaration
    val after = new.elements.singleOrNull() as? KtDeclaration
    if (before == null || after == null) return emptyList()
    val reasons = annotationReasons(before, after, onClass = false).toMutableList()
    if (before is KtCallableDeclaration && after is KtCallableDeclaration) {
        val was = KotlinChecks.of(before)
        val now = KotlinChecks.of(after)
        if (now.validations < was.validations) reasons += VALIDATION
        if (now.conditions < was.conditions) reasons += CONDITION
        if (before is KtFunction && isPublic(before) && signature(before) != signature(after)) reasons += SIGNATURE
    }
    return ordered(reasons)
}

internal fun kotlinReasonsInChange(old: CodeClass, new: CodeClass): List<String> =
    if (old is KotlinClass && new is KotlinClass) ordered(annotationReasons(old.cls, new.cls, onClass = true)) else emptyList()

private fun annotationReasons(old: KtAnnotated, new: KtAnnotated, onClass: Boolean): List<String> = buildList {
    fun written(owner: KtAnnotated, names: Set<String>) = owner.kotlinAnnotations(names).map { tokensOf(it) }.toSet()
    if (written(old, TRANSACTIONAL) != written(new, TRANSACTIONAL)) add(TRANSACTION)
    if (written(old, ACCESS_ANNOTATIONS) != written(new, ACCESS_ANNOTATIONS)) add(ACCESS)
    addAll(mappingReasons(old.kotlinWebMapping(), new.kotlinWebMapping(), onClass))
}

private fun isPublic(declaration: KtDeclaration) = generateSequence(declaration as KtModifierListOwner) { PsiTreeUtil.getParentOfType(it, KtClassOrObject::class.java) }
    .none { owner -> listOf(KtTokens.PRIVATE_KEYWORD, KtTokens.INTERNAL_KEYWORD, KtTokens.PROTECTED_KEYWORD).any(owner::hasModifier) }

private fun signature(declaration: KtCallableDeclaration): List<Any?> = listOf(
    isPublic(declaration), declaration.hasModifier(KtTokens.SUSPEND_KEYWORD), declaration.name, declaration.typeParameterList?.let(::tokensOf),
    declaration.receiverTypeReference?.let(::tokensOf), declaration.typeReference?.let(::tokensOf),
    declaration.valueParameters.map { it.isVarArg to it.typeReference?.let(::tokensOf) },
)

/** The same as [Checks], for Kotlin. `?: throw` checks a value too, and `?: return` is a condition. */
private class KotlinChecks(val validations: Int, val conditions: Int) {
    companion object {
        fun of(declaration: KtCallableDeclaration): KotlinChecks {
            var validations = countAnnotations(declaration) + declaration.valueParameters.sumOf(::countAnnotations)
            var conditions = 0
            declaration.accept(object : PsiRecursiveElementWalkingVisitor() {
                override fun visitElement(element: PsiElement) {
                    super.visitElement(element)
                    when (element) {
                        is KtIfExpression -> if (throws(element.then)) validations += parts(element.condition) else conditions += parts(element.condition)
                        is KtWhileExpressionBase -> conditions += parts(element.condition)
                        is KtBinaryExpression -> if (element.operationToken == KtTokens.ELVIS) when (element.right) {
                            is KtThrowExpression -> validations++
                            is KtReturnExpression -> conditions++
                            else -> Unit
                        }
                        is KtCallExpression -> {
                            val on = ((element.parent as? KtQualifiedExpression)?.receiverExpression as? KtNameReferenceExpression)?.getReferencedName()
                            if (element.calleeExpression?.text in CHECK_FUNCTIONS || on == "Assert" || on == "Preconditions") validations++
                        }
                    }
                }
            })
            return KotlinChecks(validations, conditions)
        }

        private fun throws(branch: KtExpression?) = branch != null && PsiTreeUtil.findChildOfType(branch, KtThrowExpression::class.java, false) != null

        private fun countAnnotations(owner: KtAnnotated) =
            owner.annotationEntries.count { entry -> entry.typeReference?.names().orEmpty().any(VALIDATION_PACKAGES::matches) }

        private fun parts(condition: KtExpression?): Int = when {
            condition == null -> 0
            condition is KtParenthesizedExpression -> parts(condition.expression)
            condition is KtBinaryExpression && (condition.operationToken == KtTokens.ANDAND || condition.operationToken == KtTokens.OROR) -> parts(condition.left) + parts(condition.right)
            else -> 1
        }
    }
}
