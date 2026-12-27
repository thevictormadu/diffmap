package dev.codemap.analysis

import com.intellij.openapi.progress.ProgressManager
import com.intellij.psi.PsiAnnotation
import com.intellij.psi.PsiClass
import com.intellij.psi.PsiElement
import com.intellij.psi.PsiField
import com.intellij.psi.PsiMethod
import com.intellij.psi.PsiPackage
import com.intellij.psi.PsiPolyVariantReference
import com.intellij.psi.PsiRecursiveElementWalkingVisitor
import com.intellij.psi.util.InheritanceUtil
import com.intellij.psi.util.PsiTreeUtil
import dev.codemap.model.CallSite
import dev.codemap.model.Certainty
import dev.codemap.model.EdgeKind
import dev.codemap.model.UnresolvedCall
import org.jetbrains.plugins.groovy.lang.psi.api.GrFunctionalExpression
import org.jetbrains.plugins.groovy.lang.psi.api.statements.GrCatchClause
import org.jetbrains.plugins.groovy.lang.psi.api.statements.GrConstructorInvocation
import org.jetbrains.plugins.groovy.lang.psi.api.statements.GrForStatement
import org.jetbrains.plugins.groovy.lang.psi.api.statements.GrIfStatement
import org.jetbrains.plugins.groovy.lang.psi.api.statements.GrLoopStatement
import org.jetbrains.plugins.groovy.lang.psi.api.statements.arguments.GrNamedArgument
import org.jetbrains.plugins.groovy.lang.psi.api.statements.clauses.GrCaseSection
import org.jetbrains.plugins.groovy.lang.psi.api.statements.expressions.GrCall
import org.jetbrains.plugins.groovy.lang.psi.api.statements.expressions.GrConditionalExpression
import org.jetbrains.plugins.groovy.lang.psi.api.statements.expressions.GrMethodCall
import org.jetbrains.plugins.groovy.lang.psi.api.statements.expressions.GrNewExpression
import org.jetbrains.plugins.groovy.lang.psi.api.statements.expressions.GrOperatorExpression
import org.jetbrains.plugins.groovy.lang.psi.api.statements.expressions.GrReferenceExpression
import org.jetbrains.plugins.groovy.lang.psi.api.statements.expressions.GrUnaryExpression
import org.jetbrains.plugins.groovy.lang.psi.api.statements.expressions.literals.GrStringInjection
import org.jetbrains.plugins.groovy.lang.psi.api.statements.expressions.path.GrIndexProperty
import org.jetbrains.plugins.groovy.lang.psi.api.statements.typedef.GrTypeDefinition
import org.jetbrains.plugins.groovy.lang.psi.api.statements.typedef.members.GrAccessorMethod
import org.jetbrains.plugins.groovy.lang.psi.api.statements.typedef.members.GrEnumConstant
import org.jetbrains.plugins.groovy.lang.psi.api.types.GrCodeReferenceElement

/**
 * The same as [javaOutgoing], for Groovy. Code in closures and anonymous classes belongs to the member around it. Without
 * types, one call can fit several methods, and each of them is only possible.
 */
internal fun groovyOutgoing(member: CodeMember, inProject: (PsiElement) -> Boolean): Outgoing {
    val collector = GroovyCallCollector(member, inProject)
    member.written.distinct().forEach(collector::visit)
    return collector.result()
}

private class GroovyCallCollector(private val member: CodeMember, private val inProject: (PsiElement) -> Boolean) {
    private class Site(val line: Int, val context: String?, val certainty: Certainty)

    private val found = LinkedHashMap<Pair<String, EdgeKind>, Pair<Target, MutableList<Site>>>()
    private val unresolved = mutableListOf<UnresolvedCall>()
    private val library = LinkedHashSet<String>()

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
            // Names of types are not calls or reads.
            if (element !is GrCodeReferenceElement && element !is PsiAnnotation) super.visitElement(element)
        }

        // Finishing an element comes after its arguments, which is the order the code runs in.
        override fun elementFinished(element: PsiElement) {
            when (element) {
                is GrMethodCall -> call(element)
                is GrNewExpression -> create(element)
                is GrConstructorInvocation -> element.resolveMethod()?.takeIf(inProject)?.let { add(it, EdgeKind.CALLS, element) }
                is GrEnumConstant -> element.resolveMethod()?.takeIf(inProject)?.let { add(it, EdgeKind.CREATES, element) }
                is GrReferenceExpression -> if ((element.parent as? GrMethodCall)?.invokedExpression != element) read(element)
                is GrOperatorExpression -> operator(element.reference, element)
                is GrUnaryExpression -> operator(element.reference, element)
                is GrIndexProperty -> {
                    operator(element.rValueReference, element)
                    operator(element.lValueReference, element)
                }
            }
        }
    })

    private fun methodsOf(call: GrCall): List<PsiMethod> {
        call.resolveMethod()?.let { return listOf(it) }
        return call.multiResolveGroovy(false).filter { it.isValidResult }.mapNotNull { it.element as? PsiMethod }.distinct()
    }

    private fun call(call: GrMethodCall) {
        val invoked = call.invokedExpression
        val at = (invoked as? GrReferenceExpression)?.referenceNameElement ?: call
        // A value is called, so it is read first.
        if (invoked is GrReferenceExpression && invoked.multiResolve(false).any { it.element is PsiField || it.element is GrAccessorMethod }) read(invoked)
        val methods = methodsOf(call)
        if (methods.isEmpty() || methods.any { isUnknownTarget(it, inProject) || isClosure(it) }) return unresolved(call)
        val (ours, others) = methods.partition(inProject)
        // Several methods of a library with one name are one line in the list.
        others.forEach { add(it, EdgeKind.CALLS, at) }
        val certainty = if (methods.size == 1 || ours.mapNotNull { targetOf(it)?.id }.distinct().size == 1 && others.isEmpty()) Certainty.EXACT else Certainty.POSSIBLE
        ours.forEach { add(it, EdgeKind.CALLS, at, certainty = certainty) }
    }

    private fun isClosure(method: PsiMethod) = method.containingClass?.qualifiedName == "groovy.lang.Closure" && (method.name == "call" || method.name == "doCall")

    private fun create(expression: GrNewExpression) {
        if (expression.arrayCount > 0 || expression.arrayDeclaration != null) return
        val anonymous = expression.anonymousClassDefinition
        val reference = anonymous?.baseClassReferenceGroovy ?: expression.referenceElement ?: return
        val constructors = if (anonymous == null) methodsOf(expression) else emptyList()
        val cls = reference.resolve() as? PsiClass
        when {
            constructors.isNotEmpty() -> constructors.forEach {
                add(it, EdgeKind.CREATES, expression, certainty = if (constructors.size == 1) Certainty.EXACT else Certainty.POSSIBLE)
            }
            cls == null -> unresolved(expression)
            inProject(cls) -> addType(cls, expression, null, Certainty.EXACT)
            anonymous == null -> library += "new ${cls.name}"
        }
        // `new Show(price: 5)` sets properties once the object is there.
        for (argument in expression.namedArguments) {
            val label = argument.label ?: continue
            (label.constructorPropertyReference as? PsiPolyVariantReference)?.let { property(it, EdgeKind.WRITES, label) }
        }
    }

    private fun read(reference: GrReferenceExpression) {
        if (reference.hasMemberPointer()) return methodPointer(reference)
        val right = reference.rValueReference
        val left = reference.lValueReference
        var known = false
        if (right != null) known = property(right, EdgeKind.READS, reference) || known
        if (left != null) known = property(left, EdgeKind.WRITES, reference) || known
        if (right == null && left == null) known = property(reference, EdgeKind.READS, reference)
        if (!known && isUntypedProperty(reference)) unresolved(reference)
    }

    /** `this.&refund` */
    private fun methodPointer(reference: GrReferenceExpression) {
        val methods = reference.multiResolve(false).mapNotNull { it.element as? PsiMethod }.distinct()
        if (methods.isEmpty()) return unresolved(reference)
        methods.forEach { add(it, if (it.isConstructor) EdgeKind.CREATES else EdgeKind.CALLS, reference, "method reference", if (methods.size == 1) Certainty.EXACT else Certainty.POSSIBLE) }
    }

    /**
     * Whether this reads a property of a value nobody gave a type, so that it could run any getter. A name that stands
     * alone, a part of a longer name, and a key of a map are not that.
     */
    private fun isUntypedProperty(reference: GrReferenceExpression): Boolean {
        val qualifier = reference.qualifierExpression ?: return false
        if (reference.parent is GrMethodCall || reference.referenceName == "class") return false
        val type = qualifier.type
        // Without a JDK the type is only known by name.
        if (InheritanceUtil.isInheritor(type, "java.util.Map") || type?.canonicalText?.substringBefore('<') in setOf("Map", "java.util.Map")) return false
        // `x.part.name` starts from a value, and `org.shop.Pay.LIMIT` from a package that is missing.
        val start = generateSequence(qualifier) { (it as? GrReferenceExpression)?.qualifierExpression }.last() as? GrReferenceExpression ?: return true
        val target = start.multiResolve(false).firstOrNull()?.element
        return target != null && target !is PsiClass && target !is PsiPackage
    }

    /** Returns whether anything was found, even if it is not worth an arrow. */
    private fun property(reference: PsiPolyVariantReference, kind: EdgeKind, at: PsiElement): Boolean {
        val all = reference.multiResolve(false).mapNotNull { it.element }.distinct()
        val certainty = if (all.size == 1) Certainty.EXACT else Certainty.POSSIBLE
        for (target in all) when (target) {
            is GrAccessorMethod -> if (inProject(target)) add(target, kind, at, certainty = certainty)
            is PsiField -> if (inProject(target)) add(target, kind, at, certainty = certainty)
            // A getter or setter somebody wrote, used like a property.
            is PsiMethod -> add(target, EdgeKind.CALLS, at, certainty = certainty)
        }
        return all.isNotEmpty()
    }

    /** Operators of the language itself, such as adding numbers, are not worth mentioning. */
    private fun operator(reference: Any?, at: PsiElement) {
        val methods = (reference as? PsiPolyVariantReference)?.multiResolve(false).orEmpty().mapNotNull { it.element as? PsiMethod }.filter(inProject).distinct()
        methods.forEach { add(it, EdgeKind.CALLS, at, certainty = if (methods.size == 1) Certainty.EXACT else Certainty.POSSIBLE) }
    }

    private fun targetOf(declaration: PsiElement) = sourceDeclaration(declaration)?.let(::codeMemberOf)

    private fun add(declaration: PsiElement, kind: EdgeKind, at: PsiElement, context: String? = null, certainty: Certainty = Certainty.EXACT) {
        if (!inProject(declaration)) {
            val method = declaration as? PsiMethod ?: return
            library += if (method.isConstructor) "new ${method.name}" else listOfNotNull(method.containingClass?.name, method.name).joinToString(".")
            return
        }
        val target = targetOf(declaration)
        when {
            target != null -> if (target.id != member.id || kind == EdgeKind.CALLS) record(Target.Member(target), kind, at, context, certainty)
            declaration is PsiMethod && declaration.isConstructor -> declaration.containingClass?.let { addType(it, at, context, certainty) }
            declaration is PsiMethod -> library += "${declaration.containingClass?.name}.${declaration.name}"
        }
    }

    private fun addType(cls: PsiClass, at: PsiElement, context: String?, certainty: Certainty) {
        val source = cls.navigationElement ?: cls
        languageOf(source)?.enclosingClass(source)?.let { record(Target.Type(it), EdgeKind.CREATES, at, context, certainty) }
    }

    private fun record(target: Target, kind: EdgeKind, at: PsiElement, context: String?, certainty: Certainty) {
        found.getOrPut(target.id to kind) { target to mutableListOf() }.second += Site(lineOf(at), context ?: contextOf(at), certainty)
    }

    private fun unresolved(call: PsiElement) {
        val text = call.text.replace(Regex("\\s+"), " ")
        unresolved += UnresolvedCall(member.id, if (text.length > 120) text.take(117) + "..." else text, lineOf(call))
    }

    /** The closest thing around [element] that decides whether, or how often, it runs. */
    private fun contextOf(element: PsiElement): String? {
        var child = element
        var parent = element.parent
        fun inside(part: PsiElement?) = part != null && PsiTreeUtil.isAncestor(part, element, false)
        while (parent != null && child !in member.written) {
            when (parent) {
                // `"${price}"` is written like a closure, but runs right there.
                is GrFunctionalExpression -> if (parent.parent !is GrStringInjection) return "closure"
                is GrTypeDefinition -> return "anonymous class"
                is GrCatchClause -> return "catch"
                is GrIfStatement -> if (!inside(parent.condition)) return "if"
                is GrConditionalExpression -> if (!inside(parent.condition)) return "if"
                is GrCaseSection -> return "switch"
                is GrForStatement -> if (!inside(parent.clause)) return "loop"
                is GrLoopStatement -> return "loop"
                // What comes after `?.` only runs for some values.
                is GrReferenceExpression -> if (parent.dotToken?.text == "?." && !inside(parent.qualifierExpression)) return "if"
            }
            child = parent
            parent = parent.parent
        }
        return null
    }
}
