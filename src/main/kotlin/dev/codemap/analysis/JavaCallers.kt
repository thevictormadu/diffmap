package dev.codemap.analysis

import com.intellij.openapi.progress.ProgressManager
import com.intellij.psi.PsiClass
import com.intellij.psi.PsiElement
import com.intellij.psi.PsiField
import com.intellij.psi.PsiMember
import com.intellij.psi.PsiMethod
import com.intellij.psi.PsiRecordComponent
import com.intellij.psi.PsiReference
import com.intellij.psi.search.GlobalSearchScope
import com.intellij.psi.search.searches.FunctionalExpressionSearch
import com.intellij.psi.search.searches.MethodReferencesSearch
import com.intellij.psi.search.searches.OverridingMethodsSearch
import com.intellij.psi.search.searches.ReferencesSearch
import com.intellij.util.Processor

/** The members that may use another one. [viaParent] holds the interface or parent methods it can be called through. */
internal class CallerSearch(val callers: List<JavaMember>, val viaParent: Set<String>, val complete: Boolean)

/** One step of callers, from the IDE's own reference search. Needs a read action. */
internal fun findCallers(member: JavaMember, scope: GlobalSearchScope, limit: Int, inProject: (PsiElement) -> Boolean): CallerSearch {
    val callers = LinkedHashMap<String, JavaMember>()
    val viaParent = mutableSetOf<String>()
    var seen = 0
    var complete = true

    val collect = Processor<PsiReference> { reference ->
        ProgressManager.checkCanceled()
        if (seen++ >= limit) {
            complete = false
            false
        } else {
            enclosingMember(reference.element)?.let { callers.putIfAbsent(it.id, it) }
            true
        }
    }
    for (element in member.elements) {
        if (!complete) break
        when (element) {
            is PsiMethod -> {
                MethodReferencesSearch.search(element, scope, true).forEach(collect)
                for (parent in element.findSuperMethods()) {
                    if (!complete || !inProject(parent)) continue
                    viaParent += memberOf(parent)?.id ?: continue
                    MethodReferencesSearch.search(parent, scope, true).forEach(collect)
                }
            }
            is PsiRecordComponent -> element.containingClass?.findMethodsByName(element.name, false)
                ?.filter { it.parameterList.isEmpty }
                ?.forEach { MethodReferencesSearch.search(it, scope, true).forEach(collect) }
            is PsiField -> ReferencesSearch.search(element, scope).forEach(collect)
        }
    }
    return CallerSearch(callers.values.toList(), viaParent, complete)
}

/** The methods that implement or override this one. [count] also includes lambdas, which have no box. */
internal class Implementations(val count: Int, val single: JavaMember?)

internal fun findImplementations(member: JavaMember, scope: GlobalSearchScope, limit: Int): Implementations {
    val method = member.elements.singleOrNull() as? PsiMethod ?: return Implementations(0, null)
    if (method.isConstructor || listOf("private", "static", "final").any(method::hasModifierProperty)) return Implementations(0, null)
    val found = mutableListOf<PsiMethod>()
    OverridingMethodsSearch.search(method, scope, true).forEach(Processor { found.add(it) && found.size < limit })
    var count = found.size
    if (method.hasModifierProperty("abstract")) {
        FunctionalExpressionSearch.search(method, scope).forEach(Processor { ++count < limit })
    }
    return Implementations(count, if (count == 1) found.singleOrNull()?.let(::memberOf) else null)
}

/** The member around [element]. Lambdas, anonymous classes and local classes belong to the member that contains them. */
internal fun enclosingMember(element: PsiElement): JavaMember? =
    generateSequence(element) { it.parent }
        .filter { it is PsiMember && it !is PsiClass && it.containingClass?.qualifiedName != null }
        .firstOrNull()?.let(::memberOf)
