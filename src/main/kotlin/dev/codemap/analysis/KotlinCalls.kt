package dev.codemap.analysis

import com.intellij.openapi.progress.ProgressManager
import com.intellij.psi.PsiClass
import com.intellij.psi.PsiElement
import com.intellij.psi.PsiField
import com.intellij.psi.PsiMember
import com.intellij.psi.PsiMethod
import com.intellij.psi.PsiRecursiveElementWalkingVisitor
import com.intellij.psi.util.PsiTreeUtil
import dev.codemap.model.CallSite
import dev.codemap.model.EdgeKind
import dev.codemap.model.MemberKind
import dev.codemap.model.UnresolvedCall
import org.jetbrains.kotlin.lexer.KtTokens
import org.jetbrains.kotlin.psi.KtAnnotationEntry
import org.jetbrains.kotlin.psi.KtArrayAccessExpression
import org.jetbrains.kotlin.psi.KtBinaryExpression
import org.jetbrains.kotlin.psi.KtCallExpression
import org.jetbrains.kotlin.psi.KtCallableReferenceExpression
import org.jetbrains.kotlin.psi.KtCatchClause
import org.jetbrains.kotlin.psi.KtClassOrObject
import org.jetbrains.kotlin.psi.KtConstructor
import org.jetbrains.kotlin.psi.KtConstructorDelegationCall
import org.jetbrains.kotlin.psi.KtElement
import org.jetbrains.kotlin.psi.KtEnumEntry
import org.jetbrains.kotlin.psi.KtExpression
import org.jetbrains.kotlin.psi.KtForExpression
import org.jetbrains.kotlin.psi.KtFunctionLiteral
import org.jetbrains.kotlin.psi.KtIfExpression
import org.jetbrains.kotlin.psi.KtLambdaExpression
import org.jetbrains.kotlin.psi.KtNameReferenceExpression
import org.jetbrains.kotlin.psi.KtNamedFunction
import org.jetbrains.kotlin.psi.KtObjectDeclaration
import org.jetbrains.kotlin.psi.KtParameter
import org.jetbrains.kotlin.psi.KtParenthesizedExpression
import org.jetbrains.kotlin.psi.KtProperty
import org.jetbrains.kotlin.psi.KtQualifiedExpression
import org.jetbrains.kotlin.psi.KtSafeQualifiedExpression
import org.jetbrains.kotlin.psi.KtTypeReference
import org.jetbrains.kotlin.psi.KtUnaryExpression
import org.jetbrains.kotlin.psi.KtValueArgumentName
import org.jetbrains.kotlin.psi.KtWhenExpression
import org.jetbrains.kotlin.psi.KtWhileExpressionBase

/** The same as [javaOutgoing], for Kotlin. Code in lambdas, local functions and object expressions belongs to the member around it. */
internal fun kotlinOutgoing(member: CodeMember, inProject: (PsiElement) -> Boolean): Outgoing {
    val collector = KotlinCallCollector(member, inProject)
    member.elements.forEach(collector::visit)
    return collector.result()
}

private class KotlinCallCollector(private val member: CodeMember, private val inProject: (PsiElement) -> Boolean) {
    private class Site(val line: Int, val context: String?)

    private val found = LinkedHashMap<Pair<String, EdgeKind>, Pair<Target, MutableList<Site>>>()
    private val unresolved = mutableListOf<UnresolvedCall>()
    private val library = LinkedHashSet<String>()

    fun result() = Outgoing(
        edges = found.entries.mapIndexed { i, (key, value) ->
            val (target, sites) = value
            // An arrow only carries a condition when none of its calls run without one.
            val context = if (sites.any { it.context == null }) null else sites.first().context
            OutgoingEdge(target, key.second, i + 1, context, sites.map { CallSite(it.line) })
        },
        unresolved = unresolved,
        libraryCalls = library.toList(),
    )

    fun visit(root: PsiElement) = root.accept(object : PsiRecursiveElementWalkingVisitor() {
        override fun visitElement(element: PsiElement) {
            ProgressManager.checkCanceled()
            // Names of types and arguments are not calls or reads.
            if (element !is KtTypeReference && element !is KtAnnotationEntry && element !is KtValueArgumentName) super.visitElement(element)
        }

        // Finishing an element comes after its arguments, which is the order the code runs in.
        override fun elementFinished(element: PsiElement) {
            when (element) {
                is KtCallExpression -> call(element)
                is KtCallableReferenceExpression -> functionReference(element)
                is KtConstructorDelegationCall -> element.calleeExpression?.let { callee ->
                    callee.targets().singleOrNull()?.takeIf(::ours)?.let { add(it, EdgeKind.CALLS, callee) }
                }
                is KtBinaryExpression -> {
                    if (element.operationToken in KtTokens.ALL_ASSIGNMENTS) assigned(element.left, element.operationReference)
                    operator(element.operationReference)
                }
                is KtUnaryExpression -> {
                    if (element.operationToken == KtTokens.PLUSPLUS || element.operationToken == KtTokens.MINUSMINUS) assigned(element.baseExpression, element.operationReference)
                    operator(element.operationReference)
                }
                is KtArrayAccessExpression -> operator(element)
                is KtNameReferenceExpression -> if (!isCalled(element)) read(element)
            }
        }
    })

    private fun isCalled(name: KtNameReferenceExpression) = when (val parent = name.parent) {
        is KtCallExpression -> parent.calleeExpression == name
        is KtCallableReferenceExpression -> parent.callableReference == name
        else -> false
    }

    private fun call(call: KtCallExpression) {
        val callee = call.calleeExpression ?: return
        val targets = if (callee is KtNameReferenceExpression) callee.targets() else emptyList()
        val functions = targets.filter { it is KtNamedFunction || it is KtConstructor<*> || it is PsiMethod || it is PsiClass || it is KtClassOrObject && it !is KtObjectDeclaration }
        when {
            functions.size == 1 -> called(functions.single(), callee, null, call)
            functions.isNotEmpty() -> unresolved(call)
            callee is KtLambdaExpression -> Unit // It runs right here.
            else -> {
                // A value is called. Only a class with its own `invoke` says what runs.
                if (callee is KtNameReferenceExpression) read(callee)
                val invoke = call.targets().filterIsInstance<KtNamedFunction>().singleOrNull { ours(it) }
                if (invoke != null) add(invoke, EdgeKind.CALLS, callee) else unresolved(call)
            }
        }
    }

    private fun functionReference(reference: KtCallableReferenceExpression) {
        val name = reference.callableReference as? KtNameReferenceExpression ?: return
        val targets = name.targets()
        val function = targets.singleOrNull { it is KtNamedFunction || it is KtConstructor<*> || it is PsiMethod || it is PsiClass || it is KtClassOrObject }
        if (function != null) called(function, name, "method reference", null) else if (targets.isEmpty()) unresolved(reference) else read(name)
    }

    private fun called(target: PsiElement, at: KtElement, context: String?, call: KtCallExpression?) {
        val name = at.text
        when {
            target is KtNamedFunction && target.isLocal -> Unit // Its code is part of this member already.
            target is KtConstructor<*> && name == "copy" && target.name != name -> library += "${target.name}.copy"
            target is KtClassOrObject && (name == "values" || name == "valueOf") -> library += "${target.name}.$name"
            target is PsiMethod && call != null && isUnknownTarget(target, ::ours) || target is KtNamedFunction && target.fqName?.asString() in REFLECTIVE_FUNCTIONS -> unresolved(call ?: at)
            target is KtConstructor<*> || target is PsiMethod && target.isConstructor -> add(target, EdgeKind.CREATES, at, context)
            target is KtClassOrObject || target is PsiClass -> if (ours(target)) addType(target, at, context) else library += "new ${(target as? PsiClass)?.name ?: (target as KtClassOrObject).name}"
            else -> add(target, EdgeKind.CALLS, at, context)
        }
    }

    /** Operators of the language itself, such as adding numbers, are not worth mentioning. */
    private fun operator(at: KtElement) = at.targets().filter { (it is KtNamedFunction || it is PsiMethod) && ours(it) }.distinct().forEach { add(it, EdgeKind.CALLS, at) }

    private fun read(name: KtNameReferenceExpression) {
        if (onlyWritten(name)) return
        for (target in name.targets()) property(target, EdgeKind.READS, name)
    }

    private fun onlyWritten(name: KtNameReferenceExpression): Boolean {
        val whole = generateSequence(name as KtExpression) { it.parent as? KtExpression }
            .takeWhile { it == name || it is KtParenthesizedExpression || (it as? KtQualifiedExpression)?.let { q -> PsiTreeUtil.isAncestor(q.selectorExpression, name, false) } == true }.last()
        val parent = whole.parent as? KtBinaryExpression ?: return false
        return parent.left == whole && parent.operationToken == KtTokens.EQ
    }

    /** `list += x` on a list only reads it, because the list itself is what changes. */
    private fun assigned(to: KtExpression?, operation: KtElement) {
        var left = to
        while (left is KtParenthesizedExpression || left is KtQualifiedExpression) left = if (left is KtQualifiedExpression) left.selectorExpression else (left as KtParenthesizedExpression).expression
        val name = left as? KtNameReferenceExpression ?: return
        if (operation.targets().any { (it as? KtNamedFunction)?.name?.endsWith("Assign") == true }) return
        for (target in name.targets()) property(target, EdgeKind.WRITES, name)
    }

    private fun property(target: PsiElement, kind: EdgeKind, at: KtElement) {
        val writes = kind == EdgeKind.WRITES
        when (target) {
            is KtProperty, is KtParameter, is KtEnumEntry -> {
                if (!ours(target)) return
                val property = kotlinMemberOf(target) ?: return
                // `field` in a getter or setter is the property's own.
                if (property.id != member.id) record(Target.Member(property), if (property.kind == MemberKind.METHOD) EdgeKind.CALLS else kind, at, null)
            }
            is PsiField -> if (ours(target)) add(target, kind, at)
            // A Java getter or setter, written like a property.
            is PsiMethod -> if (target.parameterList.isEmpty != writes) add(target, EdgeKind.CALLS, at)
        }
    }

    private fun add(declaration: PsiElement, kind: EdgeKind, at: KtElement, context: String? = null) {
        if (!ours(declaration)) {
            library += when (declaration) {
                is PsiMethod -> if (declaration.isConstructor) "new ${declaration.name}" else "${declaration.containingClass?.name}.${declaration.name}"
                is KtConstructor<*> -> "new ${declaration.name}"
                is KtNamedFunction -> PsiTreeUtil.getParentOfType(declaration, KtClassOrObject::class.java)?.let { "${it.name}." }.orEmpty() + declaration.name
                else -> return
            }
            return
        }
        val target = (if (declaration is PsiMember) sourceDeclaration(declaration) else declaration)?.let(::codeMemberOf)
        when {
            target != null -> record(Target.Member(target), kind, at, context)
            declaration is KtConstructor<*> -> addType(declaration, at, context)
            declaration is PsiMethod && declaration.isConstructor -> declaration.containingClass?.let { addType(it, at, context) }
        }
    }

    private fun addType(cls: PsiElement, at: KtElement, context: String?) {
        languageOf(cls)?.enclosingClass(cls)?.let { record(Target.Type(it), EdgeKind.CREATES, at, context) }
    }

    private fun record(target: Target, kind: EdgeKind, at: KtElement, context: String?) {
        found.getOrPut(target.id to kind) { target to mutableListOf() }.second += Site(lineOf(at), context ?: contextOf(at))
    }

    private fun unresolved(call: KtElement) {
        val whole = (call.parent as? KtQualifiedExpression)?.takeIf { it.selectorExpression == call } ?: call
        val text = whole.text.replace(Regex("\\s+"), " ")
        unresolved += UnresolvedCall(member.id, if (text.length > 120) text.take(117) + "..." else text, lineOf(call))
    }

    /** Members that a compiler plugin or Lombok generates are not always in a file, but the class around them is. */
    private fun ours(element: PsiElement) = inProject(generateSequence(element) { (it as? PsiMember)?.containingClass }.last())

    /** The closest thing around [element] that decides whether, or how often, it runs. */
    private fun contextOf(element: PsiElement): String? {
        var child = element
        var parent = element.parent
        fun inside(part: PsiElement?) = PsiTreeUtil.isAncestor(part, element, false)
        while (parent != null && child !in member.elements) {
            when (parent) {
                is KtFunctionLiteral -> return "lambda"
                is KtNamedFunction -> if (parent !in member.elements) return if (parent.name == null) "lambda" else if (parent.isLocal) "local function" else "anonymous class"
                is KtClassOrObject -> return if (parent is KtObjectDeclaration) "anonymous class" else "local class"
                is KtCatchClause -> return "catch"
                is KtIfExpression -> if (!inside(parent.condition)) return "if"
                is KtWhenExpression -> if (!inside(parent.subjectExpression)) return "when"
                is KtForExpression -> if (!inside(parent.loopRange)) return "loop"
                is KtWhileExpressionBase -> return "loop"
                // What comes after `?.` and `?:` only runs for some values.
                is KtSafeQualifiedExpression -> if (inside(parent.selectorExpression)) return "if"
                is KtBinaryExpression -> if (parent.operationToken == KtTokens.ELVIS && inside(parent.right)) return "if"
            }
            child = parent
            parent = parent.parent
        }
        return null
    }
}

private val REFLECTIVE_FUNCTIONS = setOf("kotlin.reflect.KCallable.call", "kotlin.reflect.KCallable.callBy")
