package dev.codemap.analysis

import com.intellij.openapi.progress.ProgressManager
import com.intellij.openapi.project.Project
import com.intellij.psi.PsiClass
import com.intellij.psi.PsiElement
import com.intellij.psi.PsiField
import com.intellij.psi.PsiMember
import com.intellij.psi.PsiMethod
import com.intellij.psi.PsiRecordComponent
import com.intellij.psi.PsiReference
import com.intellij.psi.search.GlobalSearchScope
import com.intellij.psi.search.PsiSearchHelper
import com.intellij.psi.search.SearchRequestCollector
import com.intellij.psi.search.SearchSession
import com.intellij.psi.search.searches.FunctionalExpressionSearch
import com.intellij.psi.search.searches.MethodReferencesSearch
import com.intellij.psi.search.searches.OverridingMethodsSearch
import com.intellij.psi.search.searches.ReferencesSearch
import com.intellij.util.Processor
import java.util.Collections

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

/**
 * The same as [findCallers] for several methods, usually of one name. The IDE then goes through the files that contain
 * the name once, not once for each method. Null when a method has more references than [limit], because then each
 * has to be searched, and stopped, on its own. Needs a read action.
 */
internal fun findCallersTogether(
    methods: List<PsiMethod>, project: Project, scope: GlobalSearchScope, limit: Int, inProject: (PsiElement) -> Boolean,
): List<CallerSearch>? {
    val parents = methods.map { method -> method.findSuperMethods().filter(inProject) }
    val found = (methods + parents.flatten()).distinct().associateWith { Collections.synchronizedList(mutableListOf<PsiElement>()) }
    val requests = SearchRequestCollector(SearchSession())
    for ((method, references) in found) {
        MethodReferencesSearch.searchOptimized(method, scope, true, requests, true) { reference, _ ->
            ProgressManager.checkCanceled()
            references.add(reference.element)
            references.size <= limit
        }
    }
    PsiSearchHelper.getInstance(project).processRequests(requests) { true }
    return methods.zip(parents).map { (method, above) ->
        val references = (listOf(method) + above).flatMap { found.getValue(it) }
        if (references.size > limit) return null
        CallerSearch(references.mapNotNull(::enclosingMember).distinctBy { it.id }, above.mapNotNull { memberOf(it)?.id }.toSet(), true)
    }
}

/** The methods that implement or override this one. [count] also includes lambdas, which have no box. */
internal class Implementations(val count: Int, val members: List<JavaMember>)

internal fun findImplementations(member: JavaMember, scope: GlobalSearchScope, limit: Int): Implementations {
    val method = member.elements.singleOrNull() as? PsiMethod ?: return Implementations(0, emptyList())
    if (method.isConstructor || listOf("private", "static", "final").any(method::hasModifierProperty)) return Implementations(0, emptyList())
    val found = mutableListOf<PsiMethod>()
    OverridingMethodsSearch.search(method, scope, true).forEach(Processor { found.add(it) && found.size < limit })
    var count = found.size
    if (method.hasModifierProperty("abstract")) {
        FunctionalExpressionSearch.search(method, scope).forEach(Processor { ++count < limit })
    }
    return Implementations(count, found.mapNotNull(::memberOf))
}

/** The member around [element]. Lambdas, anonymous classes and local classes belong to the member that contains them. */
internal fun enclosingMember(element: PsiElement): JavaMember? =
    generateSequence(element) { it.parent }
        .filter { it is PsiMember && it !is PsiClass && it.containingClass?.qualifiedName != null }
        .firstOrNull()?.let(::memberOf)
