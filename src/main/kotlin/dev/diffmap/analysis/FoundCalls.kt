package dev.diffmap.analysis

import com.intellij.psi.PsiElement
import dev.diffmap.model.CallSite
import dev.diffmap.model.Certainty
import dev.diffmap.model.EdgeKind

/** What the visitor of a member came across, in the order the code runs. Calls to the same target become one arrow. */
internal class FoundCalls {
    private class Site(val place: CallSite, val certainty: Certainty)

    private val found = LinkedHashMap<Pair<String, EdgeKind>, Pair<Target, MutableList<Site>>>()
    private var order = 0
    private var open: PsiElement? = null

    /** What one call may lead to is added once for each target, as only possible, and all of them share one place in the order. */
    fun add(target: Target, kind: EdgeKind, at: PsiElement, context: String?, certainty: Certainty = Certainty.EXACT) {
        if (certainty == Certainty.EXACT || at !== open) order++
        open = at.takeIf { certainty == Certainty.POSSIBLE }
        found.getOrPut(target.id to kind) { target to mutableListOf() }.second += Site(CallSite(lineOf(at), order, context), certainty)
    }

    fun edges(): List<OutgoingEdge> = found.entries.mapIndexed { i, (key, value) ->
        val (target, all) = value
        val sites = all.map { it.place }
        // One call that can only go here makes the arrow exact.
        val certainty = if (all.any { it.certainty == Certainty.EXACT }) Certainty.EXACT else Certainty.POSSIBLE
        // An arrow only carries a condition when none of its calls run without one.
        val context = if (sites.any { it.context == null }) null else sites.first().context
        OutgoingEdge(target, key.second, i + 1, context, sites, certainty)
    }
}
