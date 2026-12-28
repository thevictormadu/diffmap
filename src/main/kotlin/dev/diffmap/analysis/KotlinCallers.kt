package dev.diffmap.analysis

import com.intellij.openapi.progress.ProgressManager
import com.intellij.psi.PsiElement
import com.intellij.psi.PsiMethod
import com.intellij.psi.PsiReference
import com.intellij.psi.search.GlobalSearchScope
import com.intellij.psi.search.searches.FunctionalExpressionSearch
import com.intellij.psi.search.searches.MethodReferencesSearch
import com.intellij.psi.search.searches.OverridingMethodsSearch
import com.intellij.psi.search.searches.ReferencesSearch
import com.intellij.psi.util.PsiTreeUtil
import com.intellij.util.Processor
import org.jetbrains.kotlin.lexer.KtTokens
import org.jetbrains.kotlin.psi.KtClass
import org.jetbrains.kotlin.psi.KtClassInitializer
import org.jetbrains.kotlin.psi.KtClassOrObject
import org.jetbrains.kotlin.psi.KtDeclaration
import org.jetbrains.kotlin.psi.KtElement
import org.jetbrains.uast.UClass
import org.jetbrains.uast.toUElementOfType

/** The same as [findCallers], for Kotlin. The IDE's search also finds the callers written in Java. */
internal fun findKotlinCallers(member: CodeMember, scope: GlobalSearchScope, limit: Int, inProject: (PsiElement) -> Boolean): CallerSearch {
    val callers = LinkedHashMap<String, CodeMember>()
    val viaParent = mutableSetOf<String>()
    var seen = 0
    var complete = true
    val collect = Processor<PsiReference> { reference ->
        ProgressManager.checkCanceled()
        if (seen++ >= limit) complete = false else enclosingMember(reference.element)?.let { callers.putIfAbsent(it.id, it) }
        complete
    }
    val declaration = member.elements.first() as KtDeclaration
    if (declaration !is KtClassInitializer) {
        ReferencesSearch.search(declaration, scope).forEach(collect)
        val parents = if (declaration.hasModifier(KtTokens.OVERRIDE_KEYWORD)) methodsFor(declaration).flatMap { it.findSuperMethods().toList() } else emptyList()
        for (parent in parents.distinctBy { it.navigationElement }) {
            if (!complete || !inProject(parent)) continue
            viaParent += codeMemberOf(parent)?.id ?: continue
            val source = parent.navigationElement
            if (source is KtElement) ReferencesSearch.search(source, scope).forEach(collect)
            else MethodReferencesSearch.search(parent, scope, true).forEach(collect)
        }
    }
    return CallerSearch(callers.values.toList(), viaParent, complete)
}

/** What Java sees of a function or property. */
private fun methodsFor(declaration: KtDeclaration): List<PsiMethod> =
    PsiTreeUtil.getParentOfType(declaration, KtClassOrObject::class.java)?.toUElementOfType<UClass>()?.javaPsi?.methods.orEmpty()
        .filter { it.navigationElement == declaration || it.navigationElement?.parent == declaration }

/** Functions given in place of an interface with one function are only counted when they are written in Java. */
internal fun kotlinImplementations(member: CodeMember, scope: GlobalSearchScope, limit: Int): Implementations {
    val declaration = member.elements.singleOrNull() as? KtDeclaration ?: return Implementations(0, emptyList())
    val cls = PsiTreeUtil.getParentOfType(declaration, KtClassOrObject::class.java) as? KtClass
    val open = cls != null && !declaration.hasModifier(KtTokens.FINAL_KEYWORD) && !declaration.hasModifier(KtTokens.PRIVATE_KEYWORD) &&
        (cls.isInterface() || listOf(KtTokens.OPEN_KEYWORD, KtTokens.ABSTRACT_KEYWORD, KtTokens.OVERRIDE_KEYWORD).any(declaration::hasModifier))
    val methods = if (open) methodsFor(declaration) else emptyList()
    val found = LinkedHashMap<String, CodeMember>()
    for (method in methods) OverridingMethodsSearch.search(method, scope, true).forEach(Processor { over ->
        codeMemberOf(over)?.let { found.putIfAbsent(it.id, it) }
        found.size < limit
    })
    var count = found.size
    methods.singleOrNull()?.takeIf { it.hasModifierProperty("abstract") }?.let { method -> FunctionalExpressionSearch.search(method, scope).forEach(Processor { ++count < limit }) }
    return Implementations(count, found.values.toList())
}
