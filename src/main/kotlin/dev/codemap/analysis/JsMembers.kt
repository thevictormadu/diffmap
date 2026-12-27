package dev.codemap.analysis

import com.intellij.lang.ecmascript6.psi.ES6ExportDeclaration
import com.intellij.lang.ecmascript6.psi.ES6ImportDeclaration
import com.intellij.lang.ecmascript6.psi.JSClassExpression
import com.intellij.lang.ecmascript6.psi.JSExportAssignment
import com.intellij.lang.javascript.psi.JSArgumentList
import com.intellij.lang.javascript.psi.JSAssignmentExpression
import com.intellij.lang.javascript.psi.JSCallExpression
import com.intellij.lang.javascript.psi.JSEmptyStatement
import com.intellij.lang.javascript.psi.JSExpression
import com.intellij.lang.javascript.psi.JSExpressionStatement
import com.intellij.lang.javascript.psi.JSFile
import com.intellij.lang.javascript.psi.JSFunction
import com.intellij.lang.javascript.psi.JSLiteralExpression
import com.intellij.lang.javascript.psi.JSNewExpression
import com.intellij.lang.javascript.psi.JSParameter
import com.intellij.lang.javascript.psi.JSParenthesizedExpression
import com.intellij.lang.javascript.psi.JSReferenceExpression
import com.intellij.lang.javascript.psi.JSStatement
import com.intellij.lang.javascript.psi.JSStaticBlock
import com.intellij.lang.javascript.psi.JSTypeDeclarationOwner
import com.intellij.lang.javascript.psi.JSVarStatement
import com.intellij.lang.javascript.psi.JSVariable
import com.intellij.lang.javascript.psi.ecma6.TypeScriptAsExpression
import com.intellij.lang.javascript.psi.ecma6.TypeScriptEnum
import com.intellij.lang.javascript.psi.ecma6.TypeScriptModule
import com.intellij.lang.javascript.psi.ecma6.TypeScriptTypeAlias
import com.intellij.lang.javascript.psi.ecmal4.JSAttributeList
import com.intellij.lang.javascript.psi.ecmal4.JSClass
import com.intellij.psi.PsiElement
import com.intellij.psi.PsiNamedElement
import com.intellij.psi.util.CachedValueProvider
import com.intellij.psi.util.CachedValuesManager
import com.intellij.psi.util.PsiModificationTracker
import com.intellij.psi.util.PsiTreeUtil
import dev.codemap.model.ClassKind
import dev.codemap.model.MemberKind

internal const val TOP_LEVEL = "top-level code"

/**
 * One row. Code at the top of a file that is not a declaration is one row, [TOP_LEVEL]. A test, and a route whose handler
 * is written in place, are rows of their own. [functions] are the ones whose body is this row's, not a callback in it.
 */
internal class JsMember(
    id: String, kind: MemberKind, signature: String, elements: List<PsiElement>, override val owner: CodeClass, val functions: List<JSFunction>,
) : CodeMember(id, owner.id, kind, signature, elements) {
    private val layout get() = layoutOf(elements.first().containingFile as JSFile)

    /** The keywords and the type of a constant or field stand before it, in the statement around it. */
    override val written: List<PsiElement> get() = elements.map { element ->
        val around = element.parent
        when {
            around is JSExportAssignment -> around
            element is JSVariable && element !is JSParameter && (around is JSVarStatement && around.declarations.size == 1 || PsiTreeUtil.getChildrenOfType(around, JSVariable::class.java)?.size == 1 && around !is JSClass) -> around
            else -> element
        }
    }

    /** Whether [element] stands in this row but is a row of its own. */
    fun leavesOut(element: PsiElement) = signature == TOP_LEVEL && element in layout.apart

    override val tokens: List<String> by lazy { written.flatMap { tokensOf(it, ::leavesOut) } }
    override val bodyTokens: List<String> by lazy {
        when {
            kind != MemberKind.METHOD && kind != MemberKind.CONSTRUCTOR -> emptyList()
            functions.isEmpty() -> tokens
            else -> functions.mapNotNull(::bodyOf).flatMap { tokensOf(it) }
        }
    }
    override val returns: String? get() = functions.lastOrNull()?.returnTypeElement?.written()?.takeIf { it != "void" }
}

/** What a function runs: its block, or the value after its arrow. */
internal fun bodyOf(function: JSFunction): PsiElement? = function.block ?: function.lastChild.takeIf { function.isArrowFunction }

internal class JsClass(override val parent: CodeClass?, id: String, val cls: JSClass, private val layout: JsLayout) :
    CodeClass(id, id.substringAfterLast(':').substringAfterLast('.'), kindOf(cls), cls) {
    override val members get() = layout.members[id].orEmpty()
    override val isAbstract get() = cls.attributeList?.hasModifier(JSAttributeList.ModifierType.ABSTRACT) == true
    override val header get() = generateSequence(cls.firstChild) { it.nextSibling }.takeWhile { !it.text.startsWith("{") }.flatMap { tokensOf(it) }.toList()
}

/** A file, for everything outside its classes, or a namespace in one. */
internal class JsModule(id: String, name: String, kind: ClassKind, declaration: PsiElement, override val parent: CodeClass?, private val layout: JsLayout) :
    CodeClass(id, name, kind, declaration) {
    override val members get() = layout.members[id].orEmpty()
    override val header get() = emptyList<String>()
}

private fun kindOf(cls: JSClass) = when {
    cls is TypeScriptEnum -> ClassKind.ENUM
    cls.isInterface -> ClassKind.INTERFACE
    else -> ClassKind.CLASS
}

/** The boxes and rows of one file. Working it out reads the whole file, so it is kept until code changes. */
internal class JsLayout(private val file: JSFile) {
    val boxes = mutableListOf<CodeClass>()
    val members = mutableMapOf<String, List<JsMember>>()

    /** The statements that are rows of their own, though they stand among or inside others. */
    val apart = mutableSetOf<PsiElement>()

    /** Every declaration that stands for a row, which can be both a constant and the function it holds. */
    val memberOf = mutableMapOf<PsiElement, JsMember>()

    private class Row(val key: String, val kind: MemberKind, val signature: String, val element: PsiElement, val functions: List<JSFunction> = emptyList())

    private val isTest = languageFor(file.name)?.isTest(pathInProject(file)) == true

    init {
        val id = fileBoxId(file)
        val module = JsModule(id, id.substringAfterLast('/').removePrefix("file:"), ClassKind.FILE, file, null, this)
        read(module, file, isFile = true)
        // An outer box comes before what is in it. A file with only classes needs no box of its own.
        if (members[id].orEmpty().isNotEmpty()) boxes.add(0, module)
    }

    private fun read(module: JsModule, container: PsiElement, isFile: Boolean) {
        val rows = mutableListOf<Row>()
        val rest = mutableListOf<PsiElement>()
        for (statement in container.children) when (statement) {
            is ES6ImportDeclaration, is ES6ExportDeclaration, is JSEmptyStatement -> Unit
            is JSExportAssignment -> {
                val value = statement.stubSafeElement ?: statement.expression
                if (value != null && plain(value) !is JSReferenceExpression) rows += valueRow((value as? JSFunction)?.name ?: (value as? JSClass)?.name ?: "default", value, value, module) ?: continue
            }
            is JSVarStatement -> for (variable in PsiTreeUtil.findChildrenOfType(statement, JSVariable::class.java)) {
                if (PsiTreeUtil.getParentOfType(variable, JSFunction::class.java, JSClass::class.java)?.let { PsiTreeUtil.isAncestor(statement, it, true) } == true) continue
                if (requiredModule(variable) != null) continue
                rows += valueRow(variable.name ?: continue, variable, variable.initializer, module) ?: continue
            }
            is JSFunction -> rows += Row(statement.name ?: "default", MemberKind.METHOD, signatureOf(statement.name ?: "default", statement), statement, listOf(statement))
            is TypeScriptTypeAlias -> rows += Row("type ${statement.name}", MemberKind.FIELD, "type ${statement.name}", statement)
            is JSClass -> addClass(module, statement, statement.name ?: "default")
            is TypeScriptModule -> namespace(module, statement)
            is JSStatement -> statement(statement, module, rows, rest)
        }
        if (rest.isNotEmpty()) rows.add(0, Row(TOP_LEVEL, MemberKind.METHOD, TOP_LEVEL, rest.first()))
        add(module, rows, rest)
        // The statements of a namespace are seen from the box around it, but are not rows of the file.
        if (!isFile && members[module.id].orEmpty().isNotEmpty()) boxes += module
    }

    private fun namespace(around: JsModule, module: TypeScriptModule) {
        // `declare module "x"` only describes code that is elsewhere.
        val name = module.name?.takeIf { it.isNotEmpty() && module.isInternal } ?: return
        read(JsModule(freeId(nested(around, name)), name, ClassKind.OBJECT, module, around.takeIf { it.kind != ClassKind.FILE }, this), module, isFile = false)
    }

    private fun nested(around: CodeClass, name: String) = around.id + (if (around.kind == ClassKind.FILE) ":" else ".") + name

    /** An interface and a class may share a name. */
    private fun freeId(id: String) = generateSequence(1) { it + 1 }.map { if (it == 1) id else "$id ($it)" }.first { free -> boxes.none { it.id == free } }

    /** Null when the value is a class, which gets a box. */
    private fun valueRow(name: String, element: PsiElement, value: PsiElement?, module: JsModule): Row? {
        val plain = plain(value)
        if (plain is JSClassExpression) {
            addClass(module, plain, name)
            return null
        }
        val function = plain as? JSFunction ?: wrapped(plain)
        if (function != null) return Row(name, MemberKind.METHOD, signatureOf(name, function), element, listOf(function))
        val type = (element as? JSTypeDeclarationOwner)?.typeElement?.written()
        return Row(name, MemberKind.FIELD, name + (type?.let { ": $it" } ?: ""), element)
    }

    /** `memo(() => ...)` and `React.memo(...)` hold a function as much as an arrow alone does. `list.map(() => ...)` does not. */
    private fun wrapped(value: PsiElement?): JSFunction? {
        val call = value as? JSCallExpression ?: return null
        val callee = call.methodExpression as? JSReferenceExpression ?: return null
        if (call is JSNewExpression || callee.qualifier.let { it != null && it.text != "React" }) return null
        val first = plain(call.argumentList?.arguments?.firstOrNull())
        return first as? JSFunction ?: wrapped(first)
    }

    private fun statement(statement: JSStatement, module: JsModule, rows: MutableList<Row>, rest: MutableList<PsiElement>) {
        val expression = plain((statement as? JSExpressionStatement)?.expression)
        // `exports.pay = function () { }` and `Till.prototype.pay = function () { }`
        val assigned = (expression as? JSAssignmentExpression)?.let { plain(it.rOperand) as? JSFunction }
        val name = ((expression as? JSAssignmentExpression)?.definitionExpression?.expression as? JSReferenceExpression)?.referenceName
        when {
            // "use strict"
            expression is JSLiteralExpression && expression.isQuotedLiteral -> Unit
            assigned != null && name != null -> {
                apart += statement
                rows += Row(name, MemberKind.METHOD, signatureOf(name, assigned), expression, listOf(assigned))
            }
            expression is JSCallExpression && carve(statement, expression, "", rows) -> Unit
            else -> rest += statement
        }
    }

    /** Returns whether everything in the statement is a row of its own. */
    private fun carve(statement: PsiElement, call: JSCallExpression, around: String, rows: MutableList<Row>): Boolean {
        routeOf(call)?.takeIf { it.handlers.any { handler -> plain(handler) is JSFunction } }?.let { route ->
            apart += statement
            rows += Row(route.label, MemberKind.METHOD, route.label, call, route.handlers.mapNotNull { plain(it) as? JSFunction })
            return true
        }
        if (!isTest) return false
        val word = testWord(call) ?: return false
        val body = call.argumentList?.arguments.orEmpty().firstNotNullOfOrNull { plain(it) as? JSFunction }
        val title = call.argumentList?.arguments?.firstOrNull().takeIf { it !is JSFunction }?.let { (it as? JSLiteralExpression)?.stringValue ?: it.text }?.replace(Regex("\\s+"), " ")
        val name = listOf(around, title ?: word).filter { it.isNotEmpty() }.joinToString(" > ")
        if (word !in GROUPS) {
            apart += statement
            rows += Row(name, MemberKind.METHOD, name, call, listOfNotNull(body))
            return true
        }
        val inside = body?.let(::bodyOf)?.children?.filterIsInstance<JSStatement>() ?: return false
        // Carve all of them, not only up to the first that is not a test.
        val apart = inside.map { ((it as? JSExpressionStatement)?.expression as? JSCallExpression)?.let { inner -> carve(it, inner, name, rows) } == true }
        return apart.isNotEmpty() && apart.all { it }
    }

    private fun addClass(around: CodeClass, cls: JSClass, name: String) {
        val box = JsClass(around.takeIf { it.kind != ClassKind.FILE }, freeId(nested(around, name)), cls, this)
        boxes += box
        val rows = mutableListOf<Row>()
        for (function in cls.functions) {
            val written = function.name ?: continue
            when {
                function.isConstructor -> rows += Row("constructor", MemberKind.CONSTRUCTOR, signatureOf("constructor", function), function, listOf(function))
                function.isGetProperty -> rows += Row("get $written", MemberKind.METHOD, signatureOf("get $written", function), function, listOf(function))
                function.isSetProperty -> rows += Row("set $written", MemberKind.METHOD, signatureOf("set $written", function), function, listOf(function))
                else -> rows += Row(written, MemberKind.METHOD, signatureOf(written, function), function, listOf(function))
            }
        }
        // `constructor(private readonly shelf: Shelf)` declares a field.
        val parameters = cls.functions.filter { it.isConstructor }.flatMap { it.parameterVariables.toList() }.filter(::isField)
        for (field in (cls.fields.toList<PsiElement>() + parameters).distinct()) {
            val variable = field as? JSVariable
            val key = (field as? PsiNamedElement)?.name ?: continue
            val function = plain(variable?.initializer) as? JSFunction
            rows += if (function != null) Row(key, MemberKind.METHOD, signatureOf(key, function), field, listOf(function))
            else Row(key, MemberKind.FIELD, key + ((field as? JSTypeDeclarationOwner)?.typeElement?.written()?.let { ": $it" } ?: ""), field)
        }
        PsiTreeUtil.getChildrenOfType(cls, JSStaticBlock::class.java).orEmpty().forEach { rows += Row("static { }", MemberKind.CONSTRUCTOR, "static { }", it) }
        add(box, rows.sortedBy { it.element.textOffset }, emptyList())
    }

    /** Several signatures of one function are one row. */
    private fun add(box: CodeClass, rows: List<Row>, topLevel: List<PsiElement>) {
        members[box.id] = rows.groupBy { it.key }.map { (key, same) ->
            val last = same.last()
            val elements = if (key == TOP_LEVEL && topLevel.isNotEmpty()) topLevel else same.map { it.element }
            JsMember("${box.id}#$key", last.kind, last.signature, elements, box, same.flatMap { it.functions }).also { member ->
                for (element in elements + member.functions) memberOf.putIfAbsent(element, member)
            }
        }
    }
}

internal fun layoutOf(file: JSFile): JsLayout = CachedValuesManager.getCachedValue(file) {
    CachedValueProvider.Result.create(JsLayout(file), file, PsiModificationTracker.MODIFICATION_COUNT)
}

internal fun jsMemberOf(declaration: PsiElement): JsMember? = (declaration.containingFile as? JSFile)?.let { layoutOf(it).memberOf[declaration] }

/** Callbacks, and functions inside a function, belong to the row that contains them. */
internal fun jsMemberAround(element: PsiElement): JsMember? {
    val members = layoutOf(element.containingFile as? JSFile ?: return null).memberOf
    var at: PsiElement? = element
    while (at != null && at !is JSFile) {
        members[at]?.let { return it }
        // The caret on `const` or `export`.
        if (at is JSVarStatement) at.variables.firstNotNullOfOrNull { members[it] }?.let { return it }
        if (at is JSExportAssignment) (at.stubSafeElement ?: at.expression)?.let { members[it] }?.let { return it }
        at = at.parent
    }
    return null
}

internal fun jsBoxAround(element: PsiElement): CodeClass? {
    val boxes = layoutOf(element.containingFile as? JSFile ?: return null).boxes
    return generateSequence(element) { it.parent }.takeWhile { it !is JSFile }.firstNotNullOfOrNull { at -> boxes.firstOrNull { it.declaration == at } }
        ?: boxes.firstOrNull { it.kind == ClassKind.FILE }
}

/** Whether a parameter of a constructor also declares a field. */
internal fun isField(parameter: JSParameter): Boolean {
    val list = parameter.attributeList ?: return false
    return list.explicitAccessType != null || list.hasModifier(JSAttributeList.ModifierType.READONLY)
}

/** The value without the parentheses and types around it. */
internal fun plain(value: PsiElement?): PsiElement? = when (value) {
    is JSParenthesizedExpression -> plain(value.innerExpression)
    is TypeScriptAsExpression -> plain(value.expression)
    else -> value
}

internal fun PsiElement.written() = text.replace(Regex("\\s+"), " ")

private fun signatureOf(name: String, function: JSFunction) = name + "(" + function.parameters.joinToString { parameter ->
    val declared = parameter as? PsiElement
    val simple = (declared as? JSVariable)?.name ?: "{ }"
    val type = (declared as? JSTypeDeclarationOwner)?.typeElement?.written()
    (if (parameter.isRest) "..." else "") + simple + (type?.let { ": $it" } ?: "")
} + ")"

// Tests

private val GROUPS = setOf("describe", "suite", "context")
private val TEST_WORDS = GROUPS + setOf("it", "test", "beforeEach", "afterEach", "beforeAll", "afterAll", "before", "after")

/** `it("...")`, `it.only("...")` and `it.each([...])("...")` are all `it`. */
private fun testWord(call: JSCallExpression): String? {
    val start = generateSequence<JSExpression>(call) {
        when (it) {
            is JSCallExpression -> it.methodExpression
            is JSReferenceExpression -> it.qualifier
            else -> null
        }
    }.last() as? JSReferenceExpression ?: return null
    return start.referenceName?.takeIf { it in TEST_WORDS }
}

// Routes

internal class Route(val verb: String, val path: String, val handlers: List<PsiElement>) {
    val label get() = "$verb $path"
}

private val ROUTES = listOf("get", "post", "put", "patch", "delete", "options", "head").associateWith { it.uppercase() } + ("all" to "Any method")

/**
 * `app.get("/orders", handler)` on an Express app or router. A client such as `axios.get("/orders", options)` looks almost
 * the same, so it takes a function to be a route, and nothing else that made the value.
 */
internal fun routeOf(call: JSCallExpression): Route? {
    val callee = call.methodExpression as? JSReferenceExpression ?: return null
    val verb = ROUTES[callee.referenceName] ?: return null
    val on = callee.qualifier as? JSReferenceExpression ?: return null
    val arguments = call.argumentList?.arguments.orEmpty()
    val path = (arguments.firstOrNull() as? JSLiteralExpression)?.stringValue?.takeIf { it.startsWith("/") || it == "*" } ?: return null
    if (arguments.size < 2 || plain(arguments.last()).let { it !is JSFunction && it !is JSReferenceExpression }) return null
    val made = when (val target = resolved(on).singleOrNull()) {
        is JSParameter -> target.typeElement?.text?.let { it.contains("Express") || it.contains("Router") || it.contains("Application") } ?: (target.name in setOf("app", "router", "server"))
        is JSVariable -> (plain(target.initializer) as? JSCallExpression)?.methodExpression?.text?.let { it == "express" || it == "Router" || it.endsWith(".Router") } == true
        else -> false
    }
    return if (made) Route(verb, path, arguments.drop(1)) else null
}

/** The route that a function is given to as its handler. */
internal fun routeWith(handler: PsiElement): Route? {
    val list = handler.parent as? JSArgumentList ?: return null
    val call = list.parent as? JSCallExpression ?: return null
    // What stands before the last one only guards the route.
    return routeOf(call)?.takeIf { it.handlers.last() == handler }
}
