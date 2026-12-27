package dev.codemap.flow

import com.intellij.psi.PsiElement
import com.intellij.psi.search.GlobalSearchScope
import com.intellij.psi.search.searches.ReferencesSearch
import com.intellij.psi.util.PsiTreeUtil
import com.intellij.util.Processor
import com.jetbrains.python.psi.PyArgumentList
import com.jetbrains.python.psi.PyCallExpression
import com.jetbrains.python.psi.PyDecorator
import com.jetbrains.python.psi.PyExpression
import com.jetbrains.python.psi.PyFile
import com.jetbrains.python.psi.PyFunction
import com.jetbrains.python.psi.PyIfStatement
import com.jetbrains.python.psi.PyNamedParameter
import com.jetbrains.python.psi.PyReferenceExpression
import com.jetbrains.python.psi.PySequenceExpression
import com.jetbrains.python.psi.PyStringLiteralExpression
import com.jetbrains.python.psi.PyTargetExpression
import dev.codemap.analysis.PY_TOP_LEVEL
import dev.codemap.analysis.PyBox
import dev.codemap.analysis.PyMember
import dev.codemap.analysis.bare
import dev.codemap.analysis.isMainGuard
import dev.codemap.analysis.originOf
import dev.codemap.analysis.resolved
import dev.codemap.analysis.resolving
import dev.codemap.model.MemberKind

/** What an app or a router is made with, and the argument that holds the start of its paths. */
private val ROUTERS = mapOf(
    "flask.Flask" to "", "flask.Blueprint" to "url_prefix", "fastapi.FastAPI" to "", "fastapi.APIRouter" to "prefix", "fastapi.routing.APIRouter" to "prefix",
)
private val PY_VERBS = listOf("get", "post", "put", "patch", "delete", "options", "head")
private val DJANGO_PATHS = setOf("django.urls.path", "django.urls.re_path", "django.conf.urls.url", "django.conf.urls.re_path")

/** Enough to find where a view is given its path. */
private const val MAX_USES = 100

/** What a flow that starts at this row is called. Null when nothing outside the code starts it. */
internal fun pyEntryLabel(member: PyMember): String? {
    if (member.signature == PY_TOP_LEVEL) {
        val runs = member.elements.any { it is PyIfStatement && isMainGuard(it.ifPart) }
        return (if (runs) "Runs " else "Loads ") + member.owner.name
    }
    val function = member.functions.lastOrNull() as? PyFunction ?: return null
    return function.pyMapping()?.label(null) ?: djangoLabel(member, function)
}

/** The route that a Flask or FastAPI decorator gives a function. */
internal fun PyFunction.pyMapping(): Mapping? = decoratorList?.decorators.orEmpty().firstNotNullOfOrNull { decorator -> mappingOf(decorator) }

private fun mappingOf(decorator: PyDecorator): Mapping? {
    val callee = bare(decorator.callee) as? PyReferenceExpression ?: return null
    val name = callee.name ?: return null
    if (name !in PY_VERBS && name !in setOf("route", "api_route", "websocket")) return null
    val on = bare(callee.qualifier) as? PyReferenceExpression ?: return null
    val (kind, prefix) = routerOf(on) ?: return null
    val path = decorator.arguments.firstOrNull { it is PyStringLiteralExpression } ?: decorator.getKeywordArgument("path") ?: decorator.getKeywordArgument("rule")
    val methods = decorator.getKeywordArgument("methods")
    val verb = when {
        name == "websocket" -> "WebSocket"
        name in PY_VERBS -> name.uppercase()
        methods is PySequenceExpression -> methods.elements.mapNotNull { textOf(it)?.uppercase() }.joinToString("/")
        // Flask only answers GET unless it is told more.
        methods == null && kind.startsWith("flask.") -> "GET"
        else -> null
    }
    return Mapping(verb, listOf(prefix + clean(path?.let { textOf(it) ?: "{${it.text}}" } ?: "")))
}

/** What made the app or router, and the start of its paths. `redis.get("/x")` looks the same, so nothing else counts. */
private fun routerOf(name: PyReferenceExpression): Pair<String, String>? = when (val target = resolving(name.containingFile as PyFile).resolved(name).singleOrNull()) {
    is PyTargetExpression -> (bare(target.findAssignedValue()) as? PyCallExpression)?.let { made ->
        val origin = originOf(made.callee)
        ROUTERS[origin]?.let { origin!! to clean(it.takeIf(String::isNotEmpty)?.let(made::getKeywordArgument)?.let(::textOf).orEmpty()) }
    }
    is PyNamedParameter -> originOf(target.annotation?.value)?.takeIf { it in ROUTERS }?.let { it to "" }
    else -> null
}

/** `path("books/", views.show)`, and `path("books/", BookView.as_view())` for the methods of a class. */
private fun djangoLabel(member: PyMember, function: PyFunction): String? {
    val cls = (member.owner as? PyBox)?.cls
    if (member.kind != MemberKind.METHOD || cls != null && function.name !in PY_VERBS) return null
    // A view takes the request, whatever it is called.
    if (function.parameterList.parameters.size < if (cls == null) 1 else 2) return null
    var path: String? = null
    var left = MAX_USES
    ReferencesSearch.search(cls ?: function, GlobalSearchScope.projectScope(function.project)).forEach(Processor {
        path = pathWith(it.element, cls != null)
        path == null && --left > 0
    })
    return path?.let { Mapping(function.name.takeIf { cls != null }?.uppercase(), listOf(clean(it))).label(null) }
}

private fun pathWith(use: PsiElement, isClass: Boolean): String? {
    var view = use as? PyExpression ?: return null
    if (isClass) {
        val call = view.parent.parent as? PyCallExpression ?: return null
        if ((call.callee as? PyReferenceExpression)?.name != "as_view") return null
        view = call
    }
    // `path("books/", login_required(show))` too.
    var call = (view.parent as? PyArgumentList)?.parent as? PyCallExpression
    while (call != null && originOf(call.callee) !in DJANGO_PATHS) call = PsiTreeUtil.getParentOfType(call, PyCallExpression::class.java)?.takeIf { it.argumentList != null }
    return call?.arguments?.firstOrNull()?.let(::textOf)
}

private fun textOf(value: PyExpression): String? = (bare(value) as? PyStringLiteralExpression)?.stringValue
