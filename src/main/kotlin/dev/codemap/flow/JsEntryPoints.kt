package dev.codemap.flow

import com.intellij.lang.javascript.psi.JSArrayLiteralExpression
import com.intellij.lang.javascript.psi.JSCallExpression
import com.intellij.lang.javascript.psi.JSFile
import com.intellij.lang.javascript.psi.JSLiteralExpression
import com.intellij.lang.javascript.psi.JSObjectLiteralExpression
import com.intellij.lang.javascript.psi.JSReferenceExpression
import com.intellij.lang.javascript.psi.ecma6.ES6Decorator
import com.intellij.lang.javascript.psi.ecmal4.JSAttributeListOwner
import com.intellij.lang.javascript.psi.ecmal4.JSClass
import com.intellij.psi.PsiElement
import com.intellij.psi.search.GlobalSearchScope
import com.intellij.psi.search.searches.ReferencesSearch
import com.intellij.util.Processor
import dev.codemap.analysis.JsClass
import dev.codemap.analysis.JsMember
import dev.codemap.analysis.TOP_LEVEL
import dev.codemap.analysis.importOf
import dev.codemap.analysis.isKnown
import dev.codemap.analysis.layoutOf
import dev.codemap.analysis.plain
import dev.codemap.analysis.routeOf
import dev.codemap.analysis.routeWith
import dev.codemap.model.MemberKind

private const val NEST = "@nestjs/common"
private val NEST_VERBS = listOf("Get", "Post", "Put", "Delete", "Patch", "Options", "Head").associateWith { it.uppercase() } + ("All" to null)
private val NEST_LISTENERS = mapOf(
    "Cron" to "Scheduled", "Interval" to "Scheduled", "Timeout" to "Scheduled",
    "MessagePattern" to "Message", "EventPattern" to "Message", "Process" to "Message", "OnEvent" to "Event",
)

/** Enough to find where a handler is given to a router. */
private const val MAX_USES = 100

/** What a flow that starts at this row is called. Null when nothing outside the code starts it. */
internal fun jsEntryLabel(member: JsMember): String? {
    val element = member.elements.first()
    // Loading a file runs what stands at its top.
    if (member.signature == TOP_LEVEL) return "Loads ${member.owner.name}"
    if (element is JSCallExpression) return routeOf(element)?.label
    val owner = member.owner
    if (owner is JsClass) {
        element.nestMapping()?.let { return it.label(owner.cls.nestMapping()) }
        for (decorator in element.decorators()) {
            val (module, name) = decorator.origin() ?: continue
            if (module.startsWith("@nestjs/")) NEST_LISTENERS[name]?.let { return "$it: ${owner.name}.${member.name}()" }
        }
    }
    return handledRoute(member)
}

/** The route of a handler that has a name, as in `app.post("/orders", create)`. It takes what the request brings. */
private fun handledRoute(member: JsMember): String? {
    val function = member.functions.singleOrNull() ?: return null
    if (member.kind != MemberKind.METHOD || function.parameters.size !in 1..4) return null
    var label: String? = null
    var left = MAX_USES
    ReferencesSearch.search(member.elements.first(), GlobalSearchScope.projectScope(function.project)).forEach(Processor {
        val at = it.element
        if (at is JSReferenceExpression && isKnown(at)) label = routeWith(at)?.label
        label == null && --left > 0
    })
    return label
}

internal fun PsiElement.decorators(): List<ES6Decorator> = (this as? JSAttributeListOwner)?.attributeList?.decorators.orEmpty().toList()

/** The module a decorator is imported from, with its name there. */
internal fun ES6Decorator.origin(): Pair<String, String>? {
    val name = (expression as? JSCallExpression)?.methodExpression ?: expression
    val import = (name as? JSReferenceExpression)?.let(::importOf) ?: return null
    return import.module to (import.imported ?: return null)
}

/** The mapping a NestJS decorator gives a method or a controller. */
internal fun PsiElement.nestMapping(): Mapping? {
    for (decorator in decorators()) {
        val (module, name) = decorator.origin() ?: continue
        if (module != NEST || !(if (this is JSClass) name == "Controller" else name in NEST_VERBS)) continue
        return Mapping(NEST_VERBS[name], pathsIn((decorator.expression as? JSCallExpression)?.argumentList?.arguments?.firstOrNull()))
    }
    return null
}

/** `"orders"`, `["orders", "old"]` or `{ path: "orders" }` */
private fun pathsIn(value: PsiElement?): List<String> = when (val path = plain(value)) {
    is JSArrayLiteralExpression -> path.expressions.flatMap { pathsIn(it) }
    is JSObjectLiteralExpression -> pathsIn(path.findProperty("path")?.value)
    is JSLiteralExpression -> listOf(clean(path.stringValue ?: path.text))
    null -> listOf("")
    else -> listOf("/{${path.text}}")
}

/** The layer that NestJS decorators name. Anything else is not guessed. */
internal fun nestLayer(file: JSFile): String? = layoutOf(file).boxes.filterIsInstance<JsClass>().firstNotNullOfOrNull { box ->
    box.cls.decorators().firstNotNullOfOrNull { decorator ->
        when (decorator.origin()) {
            NEST to "Controller" -> "Controller"
            else -> null
        }
    }
}
