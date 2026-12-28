package dev.diffmap.analysis

import com.intellij.openapi.progress.ProgressManager
import com.intellij.psi.JavaRecursiveElementWalkingVisitor
import com.intellij.psi.PsiAnonymousClass
import com.intellij.psi.PsiCatchSection
import com.intellij.psi.PsiClass
import com.intellij.psi.PsiConditionalExpression
import com.intellij.psi.PsiDoWhileStatement
import com.intellij.psi.PsiElement
import com.intellij.psi.PsiEnumConstant
import com.intellij.psi.PsiField
import com.intellij.psi.PsiForStatement
import com.intellij.psi.PsiForeachStatement
import com.intellij.psi.PsiIfStatement
import com.intellij.psi.PsiLambdaExpression
import com.intellij.psi.PsiMethod
import com.intellij.psi.PsiMethodCallExpression
import com.intellij.psi.PsiMethodReferenceExpression
import com.intellij.psi.PsiNewExpression
import com.intellij.psi.PsiReferenceExpression
import com.intellij.psi.PsiSwitchBlock
import com.intellij.psi.PsiWhileStatement
import com.intellij.psi.util.PsiUtil
import dev.diffmap.model.CallSite
import dev.diffmap.model.EdgeKind
import dev.diffmap.model.UnresolvedCall

private val REFLECTIVE_CALLS = setOf(
    "java.lang.reflect.Method.invoke", "java.lang.reflect.Constructor.newInstance", "java.lang.Class.newInstance",
)

/**
 * Everything a member calls, creates, reads and writes, in the order it runs. Code in lambdas and
 * anonymous classes belongs to the member that contains it. Needs a read action.
 */
internal fun javaOutgoing(member: CodeMember, inProject: (PsiElement) -> Boolean): Outgoing {
    val collector = JavaCallCollector(member, inProject)
    member.elements.forEach(collector::visit)
    return collector.result()
}

private class JavaCallCollector(private val member: CodeMember, private val inProject: (PsiElement) -> Boolean) {
    private class Site(val line: Int, val context: String?)

    private val targets = LinkedHashMap<Pair<String, EdgeKind>, Pair<Target, MutableList<Site>>>()
    private val unresolved = mutableListOf<UnresolvedCall>()
    private val library = LinkedHashSet<String>()

    fun result() = Outgoing(
        edges = targets.entries.mapIndexed { i, (key, value) ->
            val (target, sites) = value
            // An arrow only carries a condition when none of its calls run without one.
            val context = if (sites.any { it.context == null }) null else sites.first().context
            OutgoingEdge(target, key.second, i + 1, context, sites.map { CallSite(it.line) })
        },
        unresolved = unresolved,
        libraryCalls = library.toList(),
    )

    fun visit(root: PsiElement) = root.accept(object : JavaRecursiveElementWalkingVisitor() {
        // Finishing an element comes after its arguments, which is the order the code runs in.
        override fun elementFinished(element: PsiElement) {
            ProgressManager.checkCanceled()
            when (element) {
                is PsiMethodCallExpression -> call(element, element.methodExpression.referenceNameElement ?: element)
                is PsiNewExpression -> if (element.classOrAnonymousClassReference != null) create(element)
                is PsiEnumConstant -> element.resolveConstructor()?.let { add(it, EdgeKind.CREATES, element) }
                is PsiMethodReferenceExpression -> methodReference(element)
                is PsiReferenceExpression -> if (element.parent !is PsiMethodCallExpression) field(element)
            }
        }
    })

    private fun call(call: PsiMethodCallExpression, at: PsiElement) {
        val method = call.resolveMethod()
        when {
            method == null -> {
                val name = call.methodExpression.referenceName
                // `super()` and `this()` with nothing written behind them are not calls anyone can follow.
                if (name != "super" && name != "this") unresolved(call)
            }
            isUnknownTarget(method, inProject) -> unresolved(call)
            else -> add(method, EdgeKind.CALLS, at)
        }
    }

    private fun create(expression: PsiNewExpression) {
        val constructor = expression.resolveConstructor()
        val cls = expression.classOrAnonymousClassReference?.resolve() as? PsiClass
        val anonymous = expression.anonymousClass != null
        when {
            constructor != null -> add(constructor, EdgeKind.CREATES, expression)
            cls == null -> unresolved(expression)
            inProject(cls) -> addType(cls, expression)
            !anonymous -> library += "new ${cls.name}"
        }
    }

    private fun methodReference(reference: PsiMethodReferenceExpression) {
        val kind = if (reference.isConstructor) EdgeKind.CREATES else EdgeKind.CALLS
        when (val target = reference.resolve()) {
            is PsiMethod -> add(target, kind, reference, "method reference")
            is PsiClass -> if (inProject(target)) addType(target, reference, "method reference") else library += "new ${target.name}"
            else -> if (!reference.isConstructor) unresolved(reference)
        }
    }

    private fun field(reference: PsiReferenceExpression) {
        val field = reference.resolve() as? PsiField ?: return
        if (!inProject(field)) return
        if (PsiUtil.isAccessedForReading(reference)) add(field, EdgeKind.READS, reference)
        if (PsiUtil.isAccessedForWriting(reference)) add(field, EdgeKind.WRITES, reference)
    }

    private fun add(declaration: PsiElement, kind: EdgeKind, at: PsiElement, context: String? = null) {
        if (!inProject(declaration)) {
            val method = declaration as PsiMethod
            library += if (method.isConstructor) "new ${method.name}" else "${method.containingClass?.name}.${method.name}"
            return
        }
        val source = sourceDeclaration(declaration)
        val target = source?.let(::codeMemberOf)
        when {
            target != null -> record(Target.Member(target), kind, at, context)
            declaration is PsiMethod && declaration.isConstructor -> declaration.containingClass?.let { addType(it, at, context) }
            // Generated methods such as an enum's values() have no box of their own.
            declaration is PsiMethod -> library += "${declaration.containingClass?.name}.${declaration.name}"
        }
    }

    private fun addType(cls: PsiClass, at: PsiElement, context: String? = null) {
        if (cls.qualifiedName != null) languageOf(cls)?.enclosingClass(cls)?.let { record(Target.Type(it), EdgeKind.CREATES, at, context) }
    }

    private fun record(target: Target, kind: EdgeKind, at: PsiElement, context: String?) {
        val sites = targets.getOrPut(target.id to kind) { target to mutableListOf() }.second
        sites += Site(lineOf(at), context ?: contextOf(at))
    }

    private fun unresolved(call: PsiElement) {
        val text = call.text.replace(Regex("\\s+"), " ")
        unresolved += UnresolvedCall(member.id, if (text.length > 120) text.take(117) + "..." else text, lineOf(call))
    }

    /** The closest thing around [element] that decides whether, or how often, it runs. */
    private fun contextOf(element: PsiElement): String? {
        var child = element
        var parent = element.parent
        while (parent != null && child !in member.elements) {
            when (parent) {
                is PsiLambdaExpression -> return "lambda"
                is PsiAnonymousClass -> if (child != parent.argumentList) return "anonymous class"
                is PsiClass -> return "local class"
                is PsiCatchSection -> return "catch"
                is PsiIfStatement -> if (child != parent.condition) return "if"
                is PsiConditionalExpression -> if (child != parent.condition) return "if"
                is PsiSwitchBlock -> if (child != parent.expression) return "switch"
                is PsiForeachStatement -> if (child != parent.iteratedValue) return "loop"
                is PsiForStatement -> if (child != parent.initialization) return "loop"
                is PsiWhileStatement, is PsiDoWhileStatement -> return "loop"
            }
            child = parent
            parent = parent.parent
        }
        return null
    }
}

/** Calls through a function value or reflection. What really runs is decided elsewhere. */
internal fun isUnknownTarget(method: PsiMethod, inProject: (PsiElement) -> Boolean): Boolean {
    val cls = method.containingClass ?: return false
    if ("${cls.qualifiedName}.${method.name}" in REFLECTIVE_CALLS) return true
    return !inProject(method) && method.hasModifierProperty("abstract") && cls.hasAnnotation("java.lang.FunctionalInterface")
}
