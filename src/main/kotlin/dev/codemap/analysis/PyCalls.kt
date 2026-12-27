package dev.codemap.analysis

import com.intellij.openapi.progress.ProgressManager
import com.intellij.psi.PsiElement
import com.intellij.psi.PsiRecursiveElementWalkingVisitor
import com.intellij.psi.search.GlobalSearchScope
import com.intellij.psi.search.PsiSearchHelper
import com.intellij.psi.search.UsageSearchContext
import com.intellij.psi.util.PsiTreeUtil
import com.jetbrains.python.PyTokenTypes
import com.jetbrains.python.psi.PyAnnotation
import com.jetbrains.python.psi.PyAugAssignmentStatement
import com.jetbrains.python.psi.PyBinaryExpression
import com.jetbrains.python.psi.PyCallExpression
import com.jetbrains.python.psi.PyCallable
import com.jetbrains.python.psi.PyCaseClause
import com.jetbrains.python.psi.PyClass
import com.jetbrains.python.psi.PyComprehensionElement
import com.jetbrains.python.psi.PyConditionalExpression
import com.jetbrains.python.psi.PyDecorator
import com.jetbrains.python.psi.PyDecoratorList
import com.jetbrains.python.psi.PyElsePart
import com.jetbrains.python.psi.PyExceptPart
import com.jetbrains.python.psi.PyExpression
import com.jetbrains.python.psi.PyFile
import com.jetbrains.python.psi.PyForPart
import com.jetbrains.python.psi.PyFunction
import com.jetbrains.python.psi.PyIfPart
import com.jetbrains.python.psi.PyIfStatement
import com.jetbrains.python.psi.PyImportElement
import com.jetbrains.python.psi.PyImportStatementBase
import com.jetbrains.python.psi.PyLambdaExpression
import com.jetbrains.python.psi.PyNamedParameter
import com.jetbrains.python.psi.PyRaiseStatement
import com.jetbrains.python.psi.PyReferenceExpression
import com.jetbrains.python.psi.PyReferenceOwner
import com.jetbrains.python.psi.PyTargetExpression
import com.jetbrains.python.psi.PyWhilePart
import com.jetbrains.python.psi.resolve.PyResolveContext
import com.jetbrains.python.psi.search.PyClassInheritorsSearch
import dev.codemap.model.CallSite
import dev.codemap.model.Certainty
import dev.codemap.model.EdgeKind
import dev.codemap.model.MemberKind
import dev.codemap.model.UnresolvedCall

/** Everything a row calls, creates, reads and writes. Code in lambdas and inner functions belongs to the row around it. */
internal fun pyOutgoing(member: PyMember, inProject: (PsiElement) -> Boolean): Outgoing {
    val collector = PyCallCollector(member, inProject)
    member.functions.filterIsInstance<PyFunction>().forEach(collector::decorators)
    member.elements.forEach { collector.visit(if (it is PyTargetExpression && it.qualifier == null) it.parent else it) }
    return collector.result()
}

/** The rows a name leads to, and what it does to them. */
private fun PyResolveContext.rowsBehind(name: PyReferenceOwner, inProject: (PsiElement) -> Boolean): List<Pair<PyMember, EdgeKind>> {
    val access = accessOf(name)
    return resolved(name).filter(inProject).flatMap { target ->
        val row = pyMemberOf(target) ?: return@flatMap emptyList()
        when {
            row.kind == MemberKind.FIELD -> access.map { row to it }
            // Reading `total` runs the function under `@property`, and writing runs the one under `@total.setter`.
            target is PyFunction && isProperty(target) -> access.mapNotNull { kind ->
                val name = target.name + if (kind == EdgeKind.WRITES) ".setter" else ""
                (row.owner.members.firstOrNull { it.name == name } as? PyMember)?.let { it to EdgeKind.CALLS }
            }
            else -> listOf(row to EdgeKind.CALLS)
        }
    }.distinct()
}

private val PROPERTIES = setOf("property", "cached_property", "setter", "deleter", "abstractproperty")
internal fun isProperty(function: PyFunction) = function.decoratorList?.decorators.orEmpty().any { it.name in PROPERTIES }

private fun accessOf(name: PsiElement): List<EdgeKind> = when {
    (name.parent as? PyAugAssignmentStatement)?.target == name -> listOf(EdgeKind.READS, EdgeKind.WRITES)
    name is PyTargetExpression -> listOf(EdgeKind.WRITES)
    else -> listOf(EdgeKind.READS)
}

private class PyCallCollector(private val member: PyMember, private val inProject: (PsiElement) -> Boolean) {
    private class Site(val line: Int, val context: String?, val certainty: Certainty)

    private val context = resolving(member.elements.first().containingFile as PyFile)
    private val origins = PyOrigins(context, inProject)
    private val found = LinkedHashMap<Pair<String, EdgeKind>, Pair<Target, MutableList<Site>>>()
    private val unresolved = mutableListOf<UnresolvedCall>()
    private val library = LinkedHashSet<String>()

    fun result() = Outgoing(
        edges = found.entries.mapIndexed { i, (key, value) ->
            val (target, all) = value
            // One call that can only go here makes the arrow exact.
            val certainty = if (all.any { it.certainty == Certainty.EXACT }) Certainty.EXACT else Certainty.POSSIBLE
            // An arrow only carries a condition when none of its calls run without one.
            val around = if (all.any { it.context == null }) null else all.first().context
            OutgoingEdge(target, key.second, i + 1, around, all.map { CallSite(it.line) }, certainty)
        },
        unresolved = unresolved,
        libraryCalls = library.toList(),
    )

    /** What a decorator returns runs instead of the function, and usually calls it. */
    fun decorators(function: PyFunction) {
        for (decorator in function.decoratorList?.decorators.orEmpty()) {
            val name = bare(decorator.callee) as? PyReferenceExpression ?: continue
            for (target in context.called(name).filter(inProject)) when (target) {
                is PyFunction -> if (!isProperty(target)) add(target, EdgeKind.CALLS, decorator, "decorator")
                is PyClass -> create(target, decorator, Certainty.EXACT, "decorator")
            }
        }
    }

    fun visit(root: PsiElement) = root.accept(object : PsiRecursiveElementWalkingVisitor() {
        override fun visitElement(element: PsiElement) {
            ProgressManager.checkCanceled()
            // Types do not run with the code, and decorators only once.
            if (element !is PyAnnotation && element !is PyDecoratorList && element !is PyImportStatementBase && !member.leavesOut(element)) super.visitElement(element)
        }

        // Finishing an element comes after its arguments, which is the order the code runs in.
        override fun elementFinished(element: PsiElement) {
            when (element) {
                is PyDecorator -> Unit
                is PyCallExpression -> call(element)
                is PyReferenceExpression -> if (!isCallee(element)) use(element)
                is PyTargetExpression -> use(element)
            }
        }
    })

    /** `(name)(...)` too. */
    private fun isCallee(name: PyExpression): Boolean {
        val outer = generateSequence<PsiElement>(name) { it.parent }.first { (it.parent as? PyExpression)?.let(::bare) != name }
        return (outer.parent as? PyCallExpression)?.callee?.let(::bare) == name
    }

    private fun call(call: PyCallExpression) {
        val callee = bare(call.callee) ?: return
        // It runs right there, and its code is this row's.
        if (callee is PyLambdaExpression) return
        if (callee !is PyReferenceExpression) return unresolved(call)
        val targets = context.called(callee)
        val (ours, others) = targets.partition(inProject)
        val known = ours.filter(::runs)
        when {
            known.isNotEmpty() -> {
                if (others.isNotEmpty()) library += nameOf(callee)
                // A function that is written inside this row is part of it.
                val away = known.filter { !isInside(it) }.distinctBy { pyMemberOf(it)?.id ?: it }
                val certainty = if (away.size == 1 && others.isEmpty()) Certainty.EXACT else Certainty.POSSIBLE
                for (target in away) if (target is PyClass) create(target, call, certainty) else add(target, EdgeKind.CALLS, callee, certainty = certainty)
            }
            // `cls()` in a class method.
            ours.any { it is PyNamedParameter && isOwnClass(it) } -> create(PsiTreeUtil.getParentOfType(ours.first(), PyClass::class.java)!!, call, Certainty.EXACT)
            others.isNotEmpty() -> library += nameOf(callee)
            isOutside(callee) -> library += nameOf(callee)
            else -> unresolved(call)
        }
    }

    /** Whether calling [target] leads to code. A value that is passed in does not say which. */
    private fun runs(target: PsiElement) = target is PyFunction || target is PyClass || target is PyTargetExpression && bare(target.findAssignedValue()) is PyLambdaExpression

    private fun isInside(target: PsiElement) = target !in member.elements && target !in member.functions && member.elements.any { PsiTreeUtil.isAncestor(it, target, true) }

    /** Whether what is called belongs to Python or to a package. */
    private fun isOutside(callee: PyReferenceExpression): Boolean {
        val on = bare(callee.qualifier) ?: return origins.of(callee) != Outside.NO
        // `self.assertEqual(...)`, where the parent is `unittest.TestCase`, and `super().__init__()`.
        val cls = PsiTreeUtil.getParentOfType(callee, PyClass::class.java)
        if (cls != null && (on.text == "super()" && callee.name.orEmpty().startsWith("__") || (on.text == "super()" || isSelf(on)) && origins.hasOutsideParent(cls))) return true
        return origins.of(on) != Outside.NO
    }

    private fun isSelf(value: PyExpression): Boolean {
        val parameter = (value as? PyReferenceExpression)?.takeIf { it.qualifier == null }?.let { context.resolved(it).singleOrNull() } as? PyNamedParameter ?: return false
        val function = PsiTreeUtil.getParentOfType(parameter, PyFunction::class.java) ?: return false
        return function.containingClass != null && function.parameterList.parameters.firstOrNull() == parameter && function.decoratorList?.findDecorator("staticmethod") == null
    }

    private fun create(cls: PyClass, at: PsiElement, certainty: Certainty, around: String? = null) {
        val own = cls.findInitOrNew(false, context.typeEvalContext)
        if (own != null) return add(own, EdgeKind.CREATES, at, around, certainty)
        pyBoxAround(cls)?.takeIf { it.declaration == cls }?.let { record(Target.Type(it), EdgeKind.CREATES, at, around, certainty) }
        // Without one of its own, the one of the parent runs.
        cls.findInitOrNew(true, context.typeEvalContext)?.takeIf(inProject)?.let { add(it, EdgeKind.CALLS, at, around, certainty) }
    }

    private fun use(name: PyReferenceOwner) {
        // `raise NotFound` makes one.
        if (name.parent is PyRaiseStatement && name is PyReferenceExpression) {
            val cls = context.called(name).filterIsInstance<PyClass>().singleOrNull()
            if (cls != null) {
                if (inProject(cls)) create(cls, name, Certainty.EXACT)
                return
            }
        }
        val rows = context.rowsBehind(name, inProject).filter { (row, _) -> row.kind != MemberKind.FIELD || row.elements.none { it == name } || name is PyTargetExpression && name.qualifier != null }
        val certainty = if (rows.distinctBy { it.first.owner.id to it.first.name.substringBefore('.') }.size == 1) Certainty.EXACT else Certainty.POSSIBLE
        for ((row, kind) in rows) {
            if (row.id == member.id) continue
            val property = kind == EdgeKind.CALLS && (row.functions.lastOrNull() as? PyFunction)?.let(::isProperty) == true
            record(Target.Member(row), kind, name, if (kind == EdgeKind.CALLS && !property) "method reference" else null, certainty)
        }
    }

    private fun add(declaration: PsiElement, kind: EdgeKind, at: PsiElement, around: String? = null, certainty: Certainty = Certainty.EXACT) {
        val target = pyMemberOf(declaration) ?: pyMemberAround(declaration) ?: return
        record(Target.Member(target), kind, at, around, certainty)
    }

    private fun record(target: Target, kind: EdgeKind, at: PsiElement, around: String?, certainty: Certainty) {
        found.getOrPut(target.id to kind) { target to mutableListOf() }.second += Site(lineOf(at), around ?: contextOf(at), certainty)
    }

    /** `requests.get(url).json` is `requests.get.json`. */
    private fun nameOf(name: PyReferenceExpression): String {
        val on = when (val before = bare(name.qualifier)) {
            is PyReferenceExpression -> nameOf(before)
            is PyCallExpression -> (before.callee as? PyReferenceExpression)?.let(::nameOf)
            else -> null
        }
        return listOfNotNull(on, name.name).joinToString(".")
    }

    private fun unresolved(call: PsiElement) {
        val text = call.onOneLine()
        unresolved += UnresolvedCall(member.id, if (text.length > 120) text.take(117) + "..." else text, lineOf(call))
    }

    /** The closest thing around [element] that decides whether, or how often, it runs. */
    private fun contextOf(element: PsiElement): String? {
        var child = element
        var parent = element.parent
        fun inside(part: PsiElement?) = part != null && PsiTreeUtil.isAncestor(part, element, false)
        while (parent != null && parent !is PyFile && child !in member.elements) {
            when (parent) {
                is PyFunction, is PyLambdaExpression -> if (parent as PyCallable !in member.functions && (parent !is PyLambdaExpression || !isCallee(parent))) return "callback"
                is PyExceptPart -> return "catch"
                is PyIfPart -> if (!inside(parent.condition) && !isMainGuard(parent)) return "if"
                is PyElsePart -> if (parent.parent is PyIfStatement) return "if"
                is PyConditionalExpression -> if (!inside(parent.condition)) return "if"
                // `ready and start()`
                is PyBinaryExpression -> if ((parent.operator == PyTokenTypes.AND_KEYWORD || parent.operator == PyTokenTypes.OR_KEYWORD) && inside(parent.rightExpression)) return "if"
                is PyCaseClause -> if (!inside(parent.pattern)) return "switch"
                is PyWhilePart -> return "loop"
                is PyForPart -> if (!inside(parent.source)) return "loop"
                is PyComprehensionElement -> if (!inside(parent.forComponents.firstOrNull()?.getIteratedList<PyExpression>())) return "loop"
            }
            child = parent
            parent = parent.parent
        }
        return null
    }
}

/** `cls` in a class method. */
private fun isOwnClass(parameter: PyNamedParameter): Boolean {
    val function = PsiTreeUtil.getParentOfType(parameter, PyFunction::class.java) ?: return false
    return function.containingClass != null && function.parameterList.parameters.firstOrNull() == parameter &&
        (function.decoratorList?.findDecorator("classmethod") != null || function.name == "__new__")
}

// Callers

/** So a common name such as `get` cannot make one search go through a whole project. */
private const val LOOKED_AT_PER_USE = 5

/** One step of callers. Every place that has the name is resolved, so a use the IDE only guesses at is left out. */
internal fun pyCallers(member: PyMember, scope: GlobalSearchScope, limit: Int, inProject: (PsiElement) -> Boolean): CallerSearch {
    val callers = LinkedHashMap<String, CodeMember>()
    val project = member.elements.first().project
    val contexts = HashMap<PsiElement, PyResolveContext>()
    val seen = mutableSetOf<PsiElement>()
    val searched = mutableSetOf<String>()
    var uses = 0
    var complete = true

    fun search(word: String, where: GlobalSearchScope, leadsHere: PyResolveContext.(PyReferenceOwner) -> Boolean) {
        if (!complete || !searched.add(word)) return
        // The IDE may call this on several threads at once, so it only collects. What each place means is worked out afterwards.
        val places = mutableListOf<PyReferenceOwner>()
        PsiSearchHelper.getInstance(project).processElementsWithWord({ at, _ ->
            ProgressManager.checkCanceled()
            if (at !is PyReferenceOwner || at !is PyReferenceExpression && at !is PyTargetExpression || (at as PyExpression).name != word) true
            else synchronized(places) {
                if (seen.add(at)) places += at
                seen.size <= limit * LOOKED_AT_PER_USE
            }
        }, where, word, UsageSearchContext.IN_CODE, true)
        if (seen.size > limit * LOOKED_AT_PER_USE) complete = false

        val otherNames = mutableListOf<String>()
        for (at in places) {
            ProgressManager.checkCanceled()
            val file = at.containingFile as? PyFile ?: continue
            if (PsiTreeUtil.getParentOfType(at, PyAnnotation::class.java) != null) continue
            if (!contexts.getOrPut(file) { resolving(file) }.leadsHere(at)) continue
            if (PsiTreeUtil.getParentOfType(at, PyImportStatementBase::class.java) != null) {
                // `from fees import fee as cost`. Other files may import that name from here.
                (at.parent as? PyImportElement)?.asName?.takeIf { it != word }?.let { otherNames += it }
                continue
            }
            if (uses++ >= limit) {
                complete = false
                break
            }
            pyMemberAround(at)?.let { callers.putIfAbsent(it.id, it) }
        }
        for (other in otherNames) search(other, where, leadsHere)
    }

    val function = member.functions.lastOrNull() as? PyFunction
    val cls = function?.containingClass
    if (member.kind == MemberKind.CONSTRUCTOR && cls != null) {
        // Classes that use this one because they have none of their own.
        val makes = PyClassInheritorsSearch.search(cls, true).findAll().filter(inProject)
        val types = resolving(cls.containingFile as PyFile).typeEvalContext
        val without = makes.filter { it.findInitOrNew(true, types) == function }
        for (one in listOf(cls) + without) search(one.name ?: continue, scope) { at ->
            at is PyReferenceExpression && (at.parent is PyCallExpression || at.parent is PyRaiseStatement || at.parent is PyImportElement) && called(at).any { it == one }
        }
        // `cls()`
        for (one in listOf(cls) + without) for (method in one.methods) {
            val parameter = method.parameterList.parameters.firstOrNull() as? PyNamedParameter ?: continue
            if (!isOwnClass(parameter)) continue
            val context = resolving(one.containingFile as PyFile)
            if (PsiTreeUtil.findChildrenOfType(method, PyCallExpression::class.java).any { call -> (bare(call.callee) as? PyReferenceExpression)?.let { it.name == parameter.name && parameter in context.resolved(it) } == true })
                pyMemberOf(method)?.let { callers.putIfAbsent(it.id, it) }
        }
        for (child in makes) child.findInitOrNew(false, types)?.let { init ->
            val context = resolving(child.containingFile as PyFile)
            if (PsiTreeUtil.findChildrenOfType(init, PyReferenceExpression::class.java).any { it.name == function.name && context.resolved(it).contains(function) }) pyMemberOf(init)?.let { callers.putIfAbsent(it.id, it) }
        }
        return CallerSearch(callers.values.toList(), emptySet(), complete)
    }

    val parents = if (function != null && cls != null) {
        val types = resolving(cls.containingFile as PyFile).typeEvalContext
        cls.getAncestorClasses(types).filter(inProject).mapNotNull { parent -> pyBoxAround(parent)?.members?.firstOrNull { it.name == member.name }?.id }.toSet()
    } else emptySet()
    val name = (member.elements.last() as? PyTargetExpression)?.name ?: function?.name ?: return CallerSearch(emptyList(), emptySet(), true)
    val wanted = parents + member.id
    search(name, scope) { at ->
        // The declaration itself.
        if (at in member.elements && (at as? PyTargetExpression)?.qualifier == null) false
        else rowsBehind(at, inProject).any { it.first.id in wanted }
    }
    return CallerSearch(callers.values.toList(), parents, complete)
}

internal fun pyImplementations(member: PyMember, scope: GlobalSearchScope, limit: Int): Implementations {
    val none = Implementations(0, emptyList())
    val cls = (member.owner as? PyBox)?.cls ?: return none
    if (member.kind != MemberKind.METHOD) return none
    val found = mutableListOf<PyMember>()
    PyClassInheritorsSearch.search(cls, true).forEach { child: PyClass ->
        if (child.containingFile.virtualFile?.let(scope::contains) == true) (pyBoxAround(child)?.members?.firstOrNull { it.name == member.name && it.kind == MemberKind.METHOD } as? PyMember)?.let { found += it }
        found.size < limit
    }
    return Implementations(found.size, found.distinctBy { it.id })
}
