package dev.diffmap.analysis

import com.intellij.lang.ecmascript6.psi.ES6ExportDefaultAssignment
import com.intellij.lang.ecmascript6.psi.ES6ImportDeclaration
import com.intellij.lang.ecmascript6.psi.ES6ImportExportSpecifier
import com.intellij.lang.ecmascript6.psi.ES6ImportExportSpecifierAlias
import com.intellij.lang.ecmascript6.psi.ES6ImportedBinding
import com.intellij.lang.ecmascript6.psi.JSExportAssignment
import com.intellij.lang.javascript.psi.JSAssignmentExpression
import com.intellij.lang.javascript.psi.JSCallExpression
import com.intellij.lang.javascript.psi.JSDefinitionExpression
import com.intellij.lang.javascript.psi.JSDestructuringElement
import com.intellij.lang.javascript.psi.JSDestructuringProperty
import com.intellij.lang.javascript.psi.JSExpression
import com.intellij.lang.javascript.psi.JSFile
import com.intellij.lang.javascript.psi.JSFunction
import com.intellij.lang.javascript.psi.JSLiteralExpression
import com.intellij.lang.javascript.psi.JSObjectLiteralExpression
import com.intellij.lang.javascript.psi.JSParameter
import com.intellij.lang.javascript.psi.JSReferenceExpression
import com.intellij.lang.javascript.psi.JSThisExpression
import com.intellij.lang.javascript.psi.JSVariable
import com.intellij.lang.javascript.psi.ecma6.TypeScriptModule
import com.intellij.lang.javascript.psi.ecmal4.JSClass
import com.intellij.lang.javascript.psi.ecmal4.JSSuperExpression
import com.intellij.lang.javascript.psi.resolve.JSResolveUtil
import com.intellij.lang.javascript.psi.stubs.JSImplicitElement
import com.intellij.lang.javascript.psi.types.JSAnyType
import com.intellij.psi.PsiElement
import com.intellij.psi.PsiPolyVariantReference
import com.intellij.psi.util.PsiTreeUtil

/** What a name in a file is imported from. [imported] is null when the name stands for the whole module or its default. */
internal class Imported(val module: String, val imported: String?)

/** What [reference] can mean, past every import and re-export. An import that leads nowhere is itself. */
internal fun resolved(reference: JSReferenceExpression): List<PsiElement> {
    val found = reference.multiResolve(false).filter { it.isValidResult }.mapNotNull { it.element }
    // For a value that can be two things, such as `A | B`, the IDE may name only the first, or nothing.
    val all = ofItsType(reference).takeIf { it.size > 1 || found.isEmpty() }.orEmpty()
    return all.ifEmpty { found }.flatMap(::behind).distinct()
}

/** Every declaration of the member [reference] names, going by the type of the value before the dot. */
private fun ofItsType(reference: JSReferenceExpression): List<PsiElement> {
    val name = reference.referenceName ?: return emptyList()
    val on = plain(reference.qualifier) as? JSExpression ?: return emptyList()
    return JSResolveUtil.getExpressionJSType(on)?.substitute()?.asRecordType()?.findPropertySignature(name)?.memberSource?.allSourceElements.orEmpty().toList()
}

/** Follows imports, re-exports, default exports and `require` to what they name. */
internal fun behind(target: PsiElement, depth: Int = 0): List<PsiElement> {
    if (depth > 10) return listOf(target)
    fun follow(next: List<PsiElement>) = next.filter { it != target }.flatMap { behind(it, depth + 1) }.distinct().ifEmpty { listOf(target) }
    return when (target) {
        // With the TypeScript service running, the IDE hands over a stand-in for what is written.
        is JSImplicitElement -> follow(listOf(target.navigationElement))
        is ES6ImportExportSpecifier -> follow(target.multiResolve(false).mapNotNull { it.element })
        // `import { fee as cost }`
        is ES6ImportExportSpecifierAlias -> follow(listOfNotNull(target.findSpecifierElement()))
        is ES6ImportedBinding -> follow(target.findReferencedElements().toList())
        is JSExportAssignment -> {
            val value = plain((target as? ES6ExportDefaultAssignment)?.namedElement ?: target.stubSafeElement ?: target.expression)
            if (value is JSReferenceExpression) follow(value.multiResolve(false).mapNotNull { it.element }) else follow(listOfNotNull(value))
        }
        // `exports.pay = ...`
        is JSDefinitionExpression -> when (val value = plain((target.parent as? JSAssignmentExpression)?.rOperand)) {
            is JSFunction -> listOf(value)
            is JSReferenceExpression -> follow(value.multiResolve(false).mapNotNull { it.element })
            else -> listOf(target)
        }
        // `const { pay } = require("./till")`
        is JSVariable -> if (target.parent is JSDestructuringProperty && requiredModule(target) != null)
            follow((target.parent.references + target.references).flatMap { r -> (r as? PsiPolyVariantReference)?.multiResolve(false)?.mapNotNull { it.element } ?: listOfNotNull(r.resolve()) })
        else listOf(target)
        else -> listOf(target)
    }
}

/** The module behind `const x = require("...")`, also when only parts of it are taken. */
internal fun requiredModule(variable: JSVariable): String? {
    if (variable is JSParameter) return null
    val value = variable.initializer ?: PsiTreeUtil.getParentOfType(variable, JSDestructuringElement::class.java)?.initializer
    // `require("x").y` also only names a part.
    val call = plain(value).let { if (it is JSReferenceExpression) it.qualifier else it } as? JSCallExpression ?: return null
    return if (call.isRequireCall) (call.argumentList?.arguments?.firstOrNull() as? JSLiteralExpression)?.stringValue else null
}

/** What the name that [reference] stands for is imported from. Null when it is declared in this file, or nowhere. */
internal fun importOf(reference: JSReferenceExpression): Imported? {
    val name = reference.referenceName ?: return null
    val file = reference.containingFile as? JSFile ?: return null
    // A name declared closer by hides the import. An import that leads to a file resolves to what is in there.
    val near = reference.multiResolve(false).mapNotNull { it.element }.firstOrNull { it.containingFile == file }
    if (near is JSVariable) return requiredModule(near)?.let { Imported(it, if (near.parent is JSDestructuringProperty) near.name else null) }
    if (near != null && PsiTreeUtil.getParentOfType(near, ES6ImportDeclaration::class.java, false) == null) return null
    for (statement in PsiTreeUtil.getChildrenOfType(file, ES6ImportDeclaration::class.java).orEmpty()) {
        val module = statement.fromClause?.referenceText?.trim('"', '\'', '`') ?: continue
        if (statement.importedBindings.any { it.name == name }) return Imported(module, null)
        statement.importSpecifiers.firstOrNull { (it.alias?.name ?: it.declaredName ?: it.name) == name }?.let { return Imported(module, it.referenceName ?: it.name) }
    }
    return null
}

/** The first name in `a.b().c`. Null when it starts with something else, such as `this`. */
internal fun startOf(expression: JSExpression?): JSReferenceExpression? {
    var at = plain(expression) as? JSExpression
    while (true) {
        at = plain(when (at) {
            is JSReferenceExpression -> at.qualifier ?: return at
            is JSCallExpression -> at.methodExpression
            else -> return null
        }) as? JSExpression
    }
}

/**
 * Whether the IDE knows what the call or read is made on. For a value without a type it offers everything of that name,
 * which is a guess.
 */
internal fun isKnown(reference: JSReferenceExpression): Boolean {
    val on = plain(reference.qualifier) as? JSExpression ?: return true
    if (on is JSSuperExpression) return true
    if (on is JSThisExpression) return on.references.any { it.resolve() is JSClass } || hasType(on)
    if (on is JSReferenceExpression && resolved(on).any {
            it is JSClass || it is JSFile || it is TypeScriptModule || it is ES6ImportedBinding || it is JSObjectLiteralExpression ||
                it is JSVariable && it !is JSParameter && (plain(it.initializer) is JSObjectLiteralExpression || requiredModule(it) != null)
        }) return true
    return hasType(on)
}

private fun hasType(expression: JSExpression): Boolean = JSResolveUtil.getExpressionJSType(expression).let { it != null && it.substitute() !is JSAnyType }

/** Whether the name leads to something outside the project that cannot be found, so nothing more is known about it. */
internal fun leadsOutside(reference: JSReferenceExpression): Boolean = importOf(reference)?.let { !it.module.startsWith(".") } == true
