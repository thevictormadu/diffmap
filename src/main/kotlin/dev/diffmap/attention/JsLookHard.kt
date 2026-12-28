package dev.diffmap.attention

import com.intellij.lang.javascript.JSTokenTypes
import com.intellij.lang.javascript.psi.JSBinaryExpression
import com.intellij.lang.javascript.psi.JSBlockStatement
import com.intellij.lang.javascript.psi.JSCallExpression
import com.intellij.lang.javascript.psi.JSCatchBlock
import com.intellij.lang.javascript.psi.JSConditionalExpression
import com.intellij.lang.javascript.psi.JSFunction
import com.intellij.lang.javascript.psi.JSIfStatement
import com.intellij.lang.javascript.psi.JSLiteralExpression
import com.intellij.lang.javascript.psi.JSNewExpression
import com.intellij.lang.javascript.psi.JSParameter
import com.intellij.lang.javascript.psi.JSParenthesizedExpression
import com.intellij.lang.javascript.psi.JSReferenceExpression
import com.intellij.lang.javascript.psi.JSReturnStatement
import com.intellij.lang.javascript.psi.JSStatement
import com.intellij.lang.javascript.psi.JSThrowStatement
import com.intellij.lang.javascript.psi.JSVarStatement
import com.intellij.lang.javascript.psi.JSWhileStatement
import com.intellij.lang.javascript.psi.ecma6.ES6Decorator
import com.intellij.lang.javascript.psi.ecmal4.JSAttributeList
import com.intellij.lang.javascript.psi.ecmal4.JSAttributeListOwner
import com.intellij.lang.javascript.psi.ecmal4.JSClass
import com.intellij.openapi.progress.ProgressManager
import com.intellij.psi.PsiElement
import com.intellij.psi.PsiRecursiveElementWalkingVisitor
import com.intellij.psi.util.PsiTreeUtil
import dev.diffmap.analysis.JsClass
import dev.diffmap.analysis.JsMember
import dev.diffmap.analysis.bodyOf
import dev.diffmap.analysis.importOf
import dev.diffmap.analysis.plain
import dev.diffmap.analysis.routeOf
import dev.diffmap.analysis.startOf
import dev.diffmap.analysis.tokensOf
import dev.diffmap.flow.decorators
import dev.diffmap.flow.nestMapping
import dev.diffmap.flow.origin
import dev.diffmap.model.MemberKind

// Rules for JavaScript and TypeScript. They go by what the browser and Node offer, and by the names of a few packages.

private val HTTP_MODULES = setOf("axios", "got", "node-fetch", "undici", "ky", "superagent", "http", "https", "http2")
private val FILE_MODULES = setOf("fs", "fs/promises", "fs-extra")
private val HTTP_GLOBALS = setOf("fetch", "XMLHttpRequest", "WebSocket", "EventSource")
private val STORAGE_GLOBALS = setOf("localStorage", "sessionStorage", "indexedDB")
private val WINDOW = setOf("window", "globalThis", "self")

/** What starts a server or only describes a request, rather than making one. */
private val NOT_A_REQUEST = setOf("createServer", "create", "Agent", "Router", "extend", "isAxiosError")

/** The reasons found in the code of one row alone. Needs a read action. */
internal fun jsReasonsInCode(member: JsMember): List<String> {
    val reasons = mutableSetOf<String>()
    for (element in member.elements) element.accept(object : PsiRecursiveElementWalkingVisitor() {
        override fun visitElement(element: PsiElement) {
            ProgressManager.checkCanceled()
            if (member.leavesOut(element)) return
            super.visitElement(element)
            when (element) {
                is JSLiteralExpression, is JSBinaryExpression ->
                    if ((element.parent as? JSBinaryExpression)?.operationSign != JSTokenTypes.PLUS && textOf(element)?.let(WRITING_SQL::matches) == true) reasons += WRITES
                is JSCatchBlock -> hiddenFailure(element.statement, PsiTreeUtil.getChildOfType(element, JSParameter::class.java)?.name, element)?.let { reasons += it }
                is JSCallExpression -> {
                    outsideReason(element)?.let { reasons += it }
                    hiddenRejection(element)?.let { reasons += it }
                }
                // `localStorage.theme = "dark"` needs no call.
                is JSReferenceExpression -> if (element.qualifier == null && element.referenceName in STORAGE_GLOBALS && isGlobal(element)) reasons += STORAGE
            }
        }
    })
    return ordered(reasons)
}

private fun outsideReason(call: JSCallExpression): String? {
    val callee = plain(call.methodExpression) as? JSReferenceExpression ?: return null
    val start = startOf(callee) ?: return null
    val import = importOf(start)
    if (import != null) return when (import.module.removePrefix("node:")) {
        in HTTP_MODULES -> HTTP.takeIf { callee.referenceName !in NOT_A_REQUEST && import.imported !in NOT_A_REQUEST }
        in FILE_MODULES -> FILES
        "child_process" -> PROCESS
        "execa" -> PROCESS
        else -> null
    }
    // `fetch(...)` and `window.fetch(...)`, but not `fetch(...).then(...)`, which is the same request.
    val name = callee.referenceName
    val isBare = callee.qualifier == null || callee.qualifier.let { it is JSReferenceExpression && it.qualifier == null && it.referenceName in WINDOW }
    return HTTP.takeIf { isBare && name in HTTP_GLOBALS && isGlobal(start) }
}

/** Whether nothing in the project gives this name another meaning. */
private fun isGlobal(name: JSReferenceExpression) = importOf(name) == null &&
    name.multiResolve(false).none { result -> result.element?.containingFile?.let { it == name.containingFile } == true }

/** What `.catch(...)` is given to do with a failure. */
private fun hiddenRejection(call: JSCallExpression): String? {
    if (call is JSNewExpression || (call.methodExpression as? JSReferenceExpression)?.let { it.referenceName == "catch" && it.qualifier != null } != true) return null
    val handler = plain(call.argumentList?.arguments?.singleOrNull()) as? JSFunction ?: return null
    val body = bodyOf(handler) ?: return null
    if (body !is JSBlockStatement) return when {
        isNull(body) -> TO_NULL
        usesFailure(body, handler.parameterVariables.firstOrNull()?.name) || PsiTreeUtil.findChildOfType(body, JSCallExpression::class.java, false) != null -> null
        else -> SWALLOWED
    }
    return hiddenFailure(body, handler.parameterVariables.firstOrNull()?.name, handler)
}

private fun hiddenFailure(block: PsiElement?, caught: String?, around: PsiElement): String? {
    if (block == null) return null
    if (PsiTreeUtil.getChildrenOfType(block, JSStatement::class.java).isNullOrEmpty()) return EMPTY_CATCH
    // What a callback returns or throws is not what the block does.
    fun <T : PsiElement> own(type: Class<T>) = PsiTreeUtil.findChildrenOfType(block, type)
        .filter { found -> PsiTreeUtil.getParentOfType(found, JSFunction::class.java, JSClass::class.java)?.let { it != around && PsiTreeUtil.isAncestor(block, it, true) } != true }
    if (own(JSReturnStatement::class.java).any { isNull(plain(it.expression)) }) return TO_NULL
    if (own(JSThrowStatement::class.java).isNotEmpty()) return null
    return if (usesFailure(block, caught)) null else SWALLOWED
}

private fun isNull(value: PsiElement?) = value is JSLiteralExpression && value.isNullLiteral || value is JSReferenceExpression && value.text == "undefined"

private fun usesFailure(block: PsiElement, caught: String?) = caught != null &&
    PsiTreeUtil.findChildrenOfType(block, JSReferenceExpression::class.java).plus(listOfNotNull(block as? JSReferenceExpression)).any { it.qualifier == null && it.referenceName == caught }

private fun textOf(value: PsiElement?): String? = when (val plain = plain(value)) {
    is JSLiteralExpression -> plain.stringValue ?: plain.text.takeIf { it.startsWith("`") }?.trim('`')
    is JSBinaryExpression -> if (plain.operationSign == JSTokenTypes.PLUS) textOf(plain.lOperand)?.let { it + (textOf(plain.rOperand) ?: "?") } else null
    else -> null
}

// Rules that compare two versions

private val ACCESS_DECORATORS = setOf("UseGuards", "Roles", "Public", "SkipAuth", "Permissions", "Auth", "RequirePermissions")
private val VALIDATION_MODULES = setOf("class-validator")

/** The reasons found by comparing two versions of a row. */
internal fun jsReasonsInChange(old: JsMember, new: JsMember): List<String> {
    val before = old.elements.last()
    val after = new.elements.last()
    val reasons = mutableListOf<String>()
    if (access(before) != access(after)) reasons += ACCESS
    reasons += mappingReasons(before.nestMapping(), after.nestMapping(), onClass = false)
    // Another guard in front of the handler of a route.
    if (before is JSCallExpression && after is JSCallExpression && guards(before) != guards(after)) reasons += ACCESS
    val was = JsChecks.of(old)
    val now = JsChecks.of(new)
    if (now.validations < was.validations) reasons += VALIDATION
    if (now.conditions < was.conditions) reasons += CONDITION
    if (old.kind == MemberKind.METHOD && old.functions.isNotEmpty() && isPublic(old) && signature(old) != signature(new)) reasons += SIGNATURE
    return ordered(reasons)
}

internal fun jsReasonsInChange(old: JsClass, new: JsClass): List<String> = ordered(
    buildList {
        if (access(old.cls) != access(new.cls)) add(ACCESS)
        addAll(mappingReasons(old.cls.nestMapping(), new.cls.nestMapping(), onClass = true))
    },
)

private fun access(element: PsiElement) = element.decorators().filter { nameOf(it) in ACCESS_DECORATORS }.map { tokensOf(it) }.toSet()
private fun nameOf(decorator: ES6Decorator) = decorator.origin()?.second ?: decorator.decoratorName

private fun guards(call: JSCallExpression) = routeOf(call)?.handlers?.dropLast(1)?.map { tokensOf(it) }

/** Whether other files can use it: it is exported, or a class member that is not private. */
private fun isPublic(member: JsMember): Boolean {
    val element = member.elements.last()
    if (element is JSCallExpression) return false
    if (member.owner is JsClass) {
        val list = (element as? JSAttributeListOwner)?.attributeList
        return !member.name.startsWith("#") && list?.accessType.let { it == null || it == JSAttributeList.AccessType.PUBLIC || it == JSAttributeList.AccessType.PACKAGE_LOCAL }
    }
    val statement = (element.parent as? JSVarStatement) ?: element
    return (statement as? JSAttributeListOwner)?.attributeList?.hasModifier(JSAttributeList.ModifierType.EXPORT) == true ||
        member.written.any { it.text.startsWith("export") }
}

private fun signature(member: JsMember): List<Any?> = member.functions.map { function ->
    listOf(function.isAsync, function.parameterList?.let { tokensOf(it) } ?: function.parameters.map { (it as PsiElement).text }, function.returnTypeElement?.let { tokensOf(it) })
}

/** How many checks a row makes. A condition with `&&` or `||` is several. */
private class JsChecks(val validations: Int, val conditions: Int) {
    companion object {
        fun of(member: JsMember): JsChecks {
            var validations = member.elements.sumOf { it.decorators().count { d -> d.origin()?.first in VALIDATION_MODULES } }
            var conditions = 0
            for (element in member.elements) element.accept(object : PsiRecursiveElementWalkingVisitor() {
                override fun visitElement(element: PsiElement) {
                    if (member.leavesOut(element)) return
                    super.visitElement(element)
                    when (element) {
                        is JSIfStatement ->
                            if (element.thenBranch?.let { PsiTreeUtil.findChildOfType(it, JSThrowStatement::class.java, false) } != null) validations += parts(element.condition)
                            else conditions += parts(element.condition)
                        is JSConditionalExpression -> conditions += parts(element.condition)
                        is JSWhileStatement -> conditions += parts(element.condition)
                        is JSCallExpression -> {
                            val callee = element.methodExpression as? JSReferenceExpression ?: return
                            if (startOf(callee)?.referenceName.let { it == "assert" || it == "invariant" }) validations++
                        }
                    }
                }
            })
            return JsChecks(validations, conditions)
        }

        private fun parts(condition: PsiElement?): Int = when {
            condition == null -> 0
            condition is JSParenthesizedExpression -> parts(condition.innerExpression)
            condition is JSBinaryExpression && (condition.operationSign == JSTokenTypes.ANDAND || condition.operationSign == JSTokenTypes.OROR) -> parts(condition.lOperand) + parts(condition.rOperand)
            else -> 1
        }
    }
}
