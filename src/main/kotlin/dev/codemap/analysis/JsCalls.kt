package dev.codemap.analysis

import com.intellij.lang.ecmascript6.psi.ES6ImportDeclaration
import com.intellij.lang.ecmascript6.psi.ES6ImportExportSpecifier
import com.intellij.lang.ecmascript6.psi.ES6ImportedBinding
import com.intellij.lang.ecmascript6.psi.JSClassExpression
import com.intellij.lang.ecmascript6.psi.JSExportAssignment
import com.intellij.lang.javascript.JSTokenTypes
import com.intellij.lang.javascript.psi.JSAssignmentExpression
import com.intellij.lang.javascript.psi.JSBinaryExpression
import com.intellij.lang.javascript.psi.JSCallExpression
import com.intellij.lang.javascript.psi.JSCaseClause
import com.intellij.lang.javascript.psi.JSCatchBlock
import com.intellij.lang.javascript.psi.JSConditionalExpression
import com.intellij.lang.javascript.psi.JSDefinitionExpression
import com.intellij.lang.javascript.psi.JSDestructuringElement
import com.intellij.lang.javascript.psi.JSDestructuringProperty
import com.intellij.lang.javascript.psi.JSElvisOwner
import com.intellij.lang.javascript.psi.JSForInStatement
import com.intellij.lang.javascript.psi.JSForStatement
import com.intellij.lang.javascript.psi.JSFunction
import com.intellij.lang.javascript.psi.JSIfStatement
import com.intellij.lang.javascript.psi.JSLiteralExpression
import com.intellij.lang.javascript.psi.JSLoopStatement
import com.intellij.lang.javascript.psi.JSNewExpression
import com.intellij.lang.javascript.psi.JSParameter
import com.intellij.lang.javascript.psi.JSPostfixExpression
import com.intellij.lang.javascript.psi.JSPrefixExpression
import com.intellij.lang.javascript.psi.JSProperty
import com.intellij.lang.javascript.psi.JSReferenceExpression
import com.intellij.lang.javascript.psi.JSVariable
import com.intellij.lang.javascript.psi.ecma6.ES6Decorator
import com.intellij.lang.javascript.psi.ecma6.JSTypeDeclaration
import com.intellij.lang.javascript.psi.ecmal4.JSClass
import com.intellij.lang.javascript.psi.ecmal4.JSSuperExpression
import com.intellij.lang.javascript.search.JSFunctionsSearch
import com.intellij.openapi.progress.ProgressManager
import com.intellij.psi.PsiElement
import com.intellij.psi.PsiNamedElement
import com.intellij.psi.PsiPolyVariantReference
import com.intellij.psi.PsiRecursiveElementWalkingVisitor
import com.intellij.psi.PsiReference
import com.intellij.psi.search.GlobalSearchScope
import com.intellij.psi.search.LocalSearchScope
import com.intellij.psi.search.SearchScope
import com.intellij.psi.search.searches.ReferencesSearch
import com.intellij.psi.util.PsiTreeUtil
import com.intellij.util.Processor
import dev.codemap.model.CallSite
import dev.codemap.model.Certainty
import dev.codemap.model.EdgeKind
import dev.codemap.model.MemberKind
import dev.codemap.model.UnresolvedCall

/** What Node and test runners add, which nothing in the code declares. */
private val NODE_GLOBALS = setOf("process", "Buffer", "global", "setImmediate", "clearImmediate")
private val TEST_GLOBALS = setOf("expect", "jest", "vi", "vitest", "assert", "cy", "describe", "it", "test", "suite", "context", "beforeEach", "afterEach", "beforeAll", "afterAll", "before", "after")

/**
 * Everything a row calls, creates, reads and writes. Code in callbacks belongs to the row around it. The IDE offers every
 * function of the right name for a call on a value without a type. That is a guess, so such a call is unresolved.
 */
internal fun jsOutgoing(member: JsMember, inProject: (PsiElement) -> Boolean): Outgoing {
    val collector = JsCallCollector(member, inProject)
    member.elements.forEach(collector::visit)
    return collector.result()
}

private class JsCallCollector(private val member: JsMember, private val inProject: (PsiElement) -> Boolean) {
    private class Site(val line: Int, val context: String?, val certainty: Certainty)

    private val found = LinkedHashMap<Pair<String, EdgeKind>, Pair<Target, MutableList<Site>>>()
    private val unresolved = mutableListOf<UnresolvedCall>()
    private val library = LinkedHashSet<String>()
    private val isTest = member.elements.first().containingFile.let { languageFor(it.name)?.isTest(pathInProject(it)) == true }

    fun result() = Outgoing(
        edges = found.entries.mapIndexed { i, (key, value) ->
            val (target, all) = value
            // One call that can only go here makes the arrow exact.
            val certainty = if (all.any { it.certainty == Certainty.EXACT }) Certainty.EXACT else Certainty.POSSIBLE
            // An arrow only carries a condition when none of its calls run without one.
            val context = if (all.any { it.context == null }) null else all.first().context
            OutgoingEdge(target, key.second, i + 1, context, all.map { CallSite(it.line) }, certainty)
        },
        unresolved = unresolved,
        libraryCalls = library.toList(),
    )

    fun visit(root: PsiElement) = root.accept(object : PsiRecursiveElementWalkingVisitor() {
        override fun visitElement(element: PsiElement) {
            ProgressManager.checkCanceled()
            // Types and decorators do not run with the code.
            if (element !is JSTypeDeclaration && element !is ES6Decorator && !member.leavesOut(element)) super.visitElement(element)
        }

        // Finishing an element comes after its arguments, which is the order the code runs in.
        override fun elementFinished(element: PsiElement) {
            when (element) {
                is JSNewExpression -> create(element)
                is JSCallExpression -> call(element)
                is JSReferenceExpression -> if (!isCallee(element)) read(element)
                is JSLiteralExpression -> tagName(element)?.let { component(element, it) }
            }
        }
    })

    private fun isCallee(reference: JSReferenceExpression): Boolean {
        val outer = generateSequence<PsiElement>(reference) { it.parent }.first { plain(it.parent) == it.parent }
        return (outer.parent as? JSCallExpression)?.methodExpression == outer
    }

    private fun call(call: JSCallExpression) {
        if (call.isRequireCall) return
        val callee = plain(call.methodExpression) ?: return
        when (callee) {
            is JSSuperExpression -> PsiTreeUtil.getParentOfType(call, JSClass::class.java)?.superClasses.orEmpty().toList()
                .let { if (it.isEmpty()) library += "super" else it.forEach { cls -> type(cls, EdgeKind.CALLS, call, Certainty.EXACT) } }
            // It runs right there, and its code is this row's.
            is JSFunction -> Unit
            is JSReferenceExpression -> callTo(callee, call)
            else -> unresolved(call)
        }
    }

    private fun callTo(callee: JSReferenceExpression, call: JSCallExpression) {
        val targets = if (isKnown(callee)) resolved(callee) else emptyList()
        val (ours, others) = targets.partition(inProject)
        val real = ours.filter { it !is ES6ImportedBinding && it !is ES6ImportExportSpecifier }
        val known = real.filter { runs(it) }
        when {
            known.isNotEmpty() -> {
                // A function that is written inside this row is part of it.
                val away = known.filter { !isInside(it) }.distinctBy(::rowOf)
                others.forEach { library(it, callee) }
                val single = others.isEmpty() && away.mapNotNull { targetOf(it)?.id }.distinct().size == 1
                away.forEach { add(it, EdgeKind.CALLS, callee.referenceNameElement ?: callee, certainty = if (single) Certainty.EXACT else Certainty.POSSIBLE) }
            }
            // `const [count, setCount] = useState(0)`: what a library handed over is the library's.
            real.any { it is JSVariable && isFromLibrary(it) } -> library += callee.referenceName ?: return
            real.isNotEmpty() -> unresolved(call)
            others.isNotEmpty() -> others.forEach { library(it, callee) }
            isOutside(callee) -> library += nameOf(callee)
            else -> unresolved(call)
        }
    }

    /** A method with several signatures is declared several times, and is one row. */
    private fun rowOf(target: PsiElement): Any = targetOf(target)?.id ?: target

    /** Whether calling [target] leads to code. A value that is passed in does not say which. */
    private fun runs(target: PsiElement): Boolean = when (target) {
        is JSFunction, is JSClass -> true
        is JSProperty -> plain(target.value) is JSFunction
        is JSParameter -> false
        is JSVariable -> plain(target.initializer) is JSFunction || jsMemberOf(target)?.kind == MemberKind.METHOD
        else -> jsMemberOf(target)?.kind == MemberKind.METHOD
    }

    private fun isInside(target: PsiElement) = target !in member.elements && target !in member.functions && member.elements.any { PsiTreeUtil.isAncestor(it, target, true) }

    private fun isFromLibrary(variable: JSVariable): Boolean {
        val value = variable.initializer ?: PsiTreeUtil.getParentOfType(variable, JSDestructuringElement::class.java)?.initializer
        val callee = (plain(value) as? JSCallExpression)?.methodExpression as? JSReferenceExpression ?: return false
        return variable !is JSParameter && (isOutside(callee) || resolved(callee).let { all -> all.isNotEmpty() && all.none(inProject) })
    }

    /** Whether the name starts at a package that cannot be found, or at something that only exists when the code runs. */
    private fun isOutside(reference: JSReferenceExpression): Boolean {
        val start = startOf(reference) ?: return false
        if (leadsOutside(start)) return true
        return start.multiResolve(false).isEmpty() && (start.referenceName in NODE_GLOBALS || isTest && start.referenceName in TEST_GLOBALS)
    }

    private fun create(expression: JSNewExpression) {
        val callee = plain(expression.methodExpression)
        if (callee is JSClass) return
        val reference = callee as? JSReferenceExpression ?: return unresolved(expression)
        val targets = if (isKnown(reference)) resolved(reference) else emptyList()
        val ours = targets.filter { inProject(it) && (it is JSClass || it is JSFunction) }
        when {
            ours.isNotEmpty() -> ours.forEach { target ->
                val certainty = if (targets.size == 1) Certainty.EXACT else Certainty.POSSIBLE
                if (target is JSClass) type(target, EdgeKind.CREATES, expression, certainty) else add(target, EdgeKind.CREATES, expression, certainty = certainty)
            }
            targets.any { !inProject(it) } || isOutside(reference) -> library += "new ${nameOf(reference)}"
            else -> unresolved(expression)
        }
    }

    /** `<BookRow/>` runs the component. Names in small letters are elements of the page. */
    private fun component(tag: JSLiteralExpression, name: String) {
        if (name.isEmpty() || name.first().isLowerCase() && '.' !in name) return
        val targets = componentsOf(tag)
        val ours = targets.filter { inProject(it) && runs(it) }.filter { !isInside(it) }
        when {
            ours.isNotEmpty() -> ours.forEach {
                val certainty = if (targets.size == 1) Certainty.EXACT else Certainty.POSSIBLE
                if (it is JSClass) type(it, EdgeKind.CREATES, tag, certainty) else add(it, EdgeKind.CALLS, tag, certainty = certainty)
            }
            targets.any(::isInside) -> Unit
            targets.any { !inProject(it) || it is ES6ImportedBinding || it is ES6ImportExportSpecifier } -> library += "<$name>"
            else -> unresolved(tag)
        }
    }

    private fun read(reference: JSReferenceExpression) {
        if (PsiTreeUtil.getParentOfType(reference, JSExportAssignment::class.java, true, JSFunction::class.java, JSClass::class.java, JSCallExpression::class.java)?.let { plain(it.expression) == reference } == true) return
        if (!isKnown(reference)) return
        val access = accessOf(reference)
        // Reading runs the getter and writing runs the setter, though both have the name.
        val targets = resolved(reference).filter { inProject(it) && !isInside(it) && jsMemberOf(it) != null }.distinctBy(::rowOf)
            .filter { it !is JSFunction || (!it.isGetProperty || EdgeKind.READS in access) && (!it.isSetProperty || EdgeKind.WRITES in access) }
        val single = targets.distinctBy { if (it is JSFunction && (it.isGetProperty || it.isSetProperty)) it.parent else it }.size == 1
        val certainty = if (single) Certainty.EXACT else Certainty.POSSIBLE
        for (target in targets) {
            val row = jsMemberOf(target)!!
            when {
                row.kind == MemberKind.FIELD -> for (kind in access) add(target, kind, reference, certainty = certainty)
                // Reading `total` runs `get total()`.
                target is JSFunction && (target.isGetProperty || target.isSetProperty) -> add(target, EdgeKind.CALLS, reference, certainty = certainty)
                row.kind == MemberKind.METHOD && row.id != member.id -> add(target, EdgeKind.CALLS, reference, "method reference", certainty)
            }
        }
    }

    private fun accessOf(reference: JSReferenceExpression): List<EdgeKind> {
        val parent = reference.parent
        val changes = parent is JSPostfixExpression || parent is JSPrefixExpression && parent.operationSign.let { it == JSTokenTypes.PLUSPLUS || it == JSTokenTypes.MINUSMINUS }
        if (changes) return listOf(EdgeKind.READS, EdgeKind.WRITES)
        if (parent !is JSDefinitionExpression) return listOf(EdgeKind.READS)
        val adds = ((parent.parent as? JSAssignmentExpression)?.operationSign ?: JSTokenTypes.EQ) != JSTokenTypes.EQ
        return if (adds) listOf(EdgeKind.READS, EdgeKind.WRITES) else listOf(EdgeKind.WRITES)
    }

    /** Several declarations can stand for one row, and a function inside another row is that row's. */
    private fun targetOf(declaration: PsiElement): CodeMember? = jsMemberOf(declaration) ?: jsMemberAround(declaration)

    private fun type(cls: JSClass, kind: EdgeKind, at: PsiElement, certainty: Certainty) {
        if (!inProject(cls)) {
            library += (if (kind == EdgeKind.CREATES) "new " else "") + (cls.name ?: return)
            return
        }
        val constructor = cls.constructor
        if (constructor != null) return add(constructor, kind, at, certainty = certainty)
        // Nothing runs when a parent without a constructor is set up.
        if (kind == EdgeKind.CREATES) jsBoxAround(cls)?.let { record(Target.Type(it), kind, at, null, certainty) }
    }

    private fun add(declaration: PsiElement, kind: EdgeKind, at: PsiElement, context: String? = null, certainty: Certainty = Certainty.EXACT) {
        val target = targetOf(declaration) ?: return
        if (target.id != member.id || kind == EdgeKind.CALLS) record(Target.Member(target), kind, at, context, certainty)
    }

    private fun record(target: Target, kind: EdgeKind, at: PsiElement, context: String?, certainty: Certainty) {
        found.getOrPut(target.id to kind) { target to mutableListOf() }.second += Site(lineOf(at), context ?: contextOf(at), certainty)
    }

    private fun library(target: PsiElement, callee: JSReferenceExpression) {
        val owner = (target as? JSFunction)?.let { PsiTreeUtil.getParentOfType(it, JSClass::class.java) }?.name
        library += if (owner != null) "$owner.${callee.referenceName}" else nameOf(callee)
    }

    /** `expect(total).toBe` is `expect.toBe`. */
    private fun nameOf(reference: JSReferenceExpression): String {
        val on = when (val before = plain(reference.qualifier)) {
            is JSReferenceExpression -> nameOf(before)
            is JSCallExpression -> (before.methodExpression as? JSReferenceExpression)?.let(::nameOf)
            else -> null
        }
        return listOfNotNull(on, reference.referenceName).joinToString(".")
    }

    private fun unresolved(call: PsiElement) {
        val text = call.written()
        unresolved += UnresolvedCall(member.id, if (text.length > 120) text.take(117) + "..." else text, lineOf(call))
    }

    /** The closest thing around [element] that decides whether, or how often, it runs. */
    private fun contextOf(element: PsiElement): String? {
        var child = element
        var parent = element.parent
        fun inside(part: PsiElement?) = part != null && PsiTreeUtil.isAncestor(part, element, false)
        while (parent != null && child !in member.elements) {
            when (parent) {
                is JSFunction -> if (parent !in member.functions && !runsAtOnce(parent)) return "callback"
                is JSClassExpression -> return "anonymous class"
                is JSCatchBlock -> return "catch"
                is JSIfStatement -> if (!inside(parent.condition)) return "if"
                is JSConditionalExpression -> if (!inside(parent.condition)) return "if"
                // `ready && start()`
                is JSBinaryExpression -> if (parent.operationSign in SHORTCUTS && inside(parent.rOperand)) return "if"
                is JSCaseClause -> if (!inside(parent.caseExpression)) return "switch"
                is JSForInStatement -> if (inside(parent.body)) return "loop"
                is JSForStatement -> if (!inside(parent.initialization) && !inside(parent.varDeclaration)) return "loop"
                is JSLoopStatement -> return "loop"
                // What comes after `?.` only runs for some values.
                is JSElvisOwner -> if (parent.isElvis && !(parent is JSReferenceExpression && inside(parent.qualifier)) && !(parent is JSCallExpression && inside(parent.methodExpression))) return "if"
            }
            child = parent
            parent = parent.parent
        }
        return null
    }

    private fun runsAtOnce(function: JSFunction): Boolean {
        val outer = generateSequence<PsiElement>(function) { it.parent }.first { plain(it.parent) == it.parent }
        return (outer.parent as? JSCallExpression)?.methodExpression == outer
    }
}

private val SHORTCUTS = setOf(JSTokenTypes.ANDAND, JSTokenTypes.OROR, JSTokenTypes.QUEST_QUEST)

/**
 * The name of a JSX tag, which the IDE sees as a literal. Its own class for one is part of its XML support, which has moved
 * between versions, so it is not named here.
 */
private fun tagName(element: PsiElement): String? = if (element is JSLiteralExpression && element.text.startsWith("<")) (element as? PsiNamedElement)?.name else null

private fun componentsOf(tag: PsiElement): List<PsiElement> = tag.references
    .flatMap { r -> (r as? PsiPolyVariantReference)?.multiResolve(false)?.mapNotNull { it.element } ?: listOfNotNull(r.resolve()) }
    .flatMap { behind(it) }.distinct()

// Callers

/** One step of callers, from the IDE's own reference search. A use that the IDE only guesses at is left out, as in [jsOutgoing]. */
internal fun jsCallers(member: JsMember, scope: GlobalSearchScope, limit: Int, inProject: (PsiElement) -> Boolean): CallerSearch {
    val callers = LinkedHashMap<String, CodeMember>()
    val viaParent = mutableSetOf<String>()
    val searched = mutableSetOf<PsiElement>()
    var seen = 0
    var complete = true

    fun search(target: PsiElement, name: String?, where: SearchScope, created: Boolean) {
        if (!complete || !searched.add(target)) return
        val renamed = mutableListOf<Pair<PsiElement, SearchScope>>()
        ReferencesSearch.search(target, where).forEach(Processor<PsiReference> { reference ->
            ProgressManager.checkCanceled()
            val at = reference.element
            // Another name for it, which the search does not follow by itself.
            when (at) {
                is ES6ImportExportSpecifier -> if ((at.alias?.name ?: at.declaredName) != name) renamed += (at.alias ?: at) to (if (at.declaration is ES6ImportDeclaration) LocalSearchScope(at.containingFile) else scope)
                is ES6ImportedBinding -> if (at.name != name) renamed += at to LocalSearchScope(at.containingFile)
                is JSReferenceExpression -> (at.parent as? JSExportAssignment)?.let { renamed += it to scope }
            }
            if (!isUse(at, created)) return@Processor true
            if (seen++ >= limit) {
                complete = false
                return@Processor false
            }
            enclosingMember(at)?.let { callers.putIfAbsent(it.id, it) }
            true
        })
        for ((next, there) in renamed) search(next, (next as? PsiNamedElement)?.name, there, created)
    }

    for (element in member.elements) {
        if (member.kind == MemberKind.CONSTRUCTOR) {
            val cls = PsiTreeUtil.getParentOfType(element, JSClass::class.java) ?: continue
            search(cls, cls.name, scope, created = true)
            continue
        }
        search(element, (element as? PsiNamedElement)?.name, scope, created = false)
        if (element is JSFunction && !element.isConstructor) for (parent in parentsOf(element)) {
            if (!inProject(parent)) continue
            viaParent += jsMemberOf(parent)?.id ?: continue
            search(parent, parent.name, scope, created = false)
        }
    }
    return CallerSearch(callers.values.toList(), viaParent, complete)
}

/** The same method in the classes and interfaces above. */
private fun parentsOf(method: JSFunction): List<JSFunction> {
    val name = method.name ?: return emptyList()
    val seen = LinkedHashSet<JSClass>()
    fun add(cls: JSClass) {
        for (parent in cls.superClasses.toList() + cls.implementedInterfaces) if (seen.add(parent)) add(parent)
    }
    add(PsiTreeUtil.getParentOfType(method, JSClass::class.java) ?: return emptyList())
    return seen.mapNotNull { it.findFunctionByNameAndKind(name, method.kind) }.filter { it != method }
}

/** [created] picks what makes an object of a class, rather than every mention of it. */
private fun isUse(element: PsiElement, created: Boolean): Boolean {
    if (PsiTreeUtil.getParentOfType(element, JSTypeDeclaration::class.java, ES6Decorator::class.java) != null) return false
    return when (element) {
        is JSLiteralExpression -> tagName(element) != null
        is JSReferenceExpression -> isKnown(element) && (!created || element.parent is JSNewExpression)
        is JSDestructuringProperty -> false
        else -> false
    }
}

internal fun jsImplementations(member: CodeMember, scope: GlobalSearchScope, limit: Int): Implementations {
    val method = member.elements.lastOrNull() as? JSFunction ?: return Implementations(0, emptyList())
    val cls = PsiTreeUtil.getParentOfType(method, JSClass::class.java)
    if (method.isConstructor || cls == null || jsMemberOf(method)?.owner?.declaration != cls) return Implementations(0, emptyList())
    val found = LinkedHashSet<JSFunction>()
    val collect = Processor<JSFunction> { if (it != method && it.containingFile.virtualFile?.let(scope::contains) == true) found.add(it); found.size < limit }
    if (cls.isInterface) JSFunctionsSearch.searchImplementingFunctions(method, true).forEach(collect)
    JSFunctionsSearch.searchOverridingFunctions(method, true).forEach(collect)
    val members = found.mapNotNull(::jsMemberOf).distinctBy { it.id }
    return Implementations(members.size, members)
}
