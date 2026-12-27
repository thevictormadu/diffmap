package dev.codemap.flow

/** What the finder needs to know about the code. Ids are those of members. */
internal interface CallSource {
    suspend fun callers(id: String): Callers

    /** In the order they run. Something that implements a method comes as a call from it. */
    suspend fun callees(id: String): List<Callee>

    /** Says what is asked next, so that it can be looked up together. Changes no answer. */
    suspend fun prepareCallers(ids: List<String>) = Unit
    suspend fun prepareCallees(ids: List<String>) = Unit
    fun entryLabel(id: String): String?
    fun isTest(id: String): Boolean
    fun isMethod(id: String): Boolean
}

/** [viaParent] holds the interface or parent methods that lead to the member. */
internal class Callers(val ids: List<String>, val viaParent: Set<String>, val complete: Boolean)

/** [possible] marks one of the methods that may run behind an interface or parent method. */
internal class Callee(val id: String, val context: String?, val possible: Boolean = false)

/** [reached] also holds constructors and fields, which are not steps. [label] is null when no entry point leads here. */
internal class FoundFlow(
    val start: String, val label: String?, val steps: List<String>, val conditions: Map<String, String>,
    val reached: Set<String>, val notFollowed: Int,
)

/** [untested] is only filled in where the whole search upwards could be finished. */
internal class FoundFlows(val flows: List<FoundFlow>, val untested: Set<String>, val complete: Boolean)

/**
 * Finds the flows that lead to [roots]. It climbs from them to the entry points, then follows each entry point down
 * again. On the way down it stays with [onMap], what was found on the way up and what those call directly. So a flow
 * has no gaps on the way to the change, but does not grow into code that has nothing to do with it.
 */
internal class FlowFinder(private val code: CallSource, private val roots: List<String>, private val onMap: Set<String>, private val limit: Int) {
    private val callers = LinkedHashMap<String, List<String>>()
    private val viaParent = mutableSetOf<String>()
    private val unfinished = mutableSetOf<String>()

    suspend fun find(): FoundFlows {
        climb()
        val found = callers.keys.filterNot(code::isTest)
        val onTheWay = found + viaParent
        code.prepareCallees(found)
        code.prepareCallees(viaParent.toList())
        val beside = onTheWay.flatMap { code.callees(it) }.filter { !it.possible }.map { it.id }
        val allowed = onMap + onTheWay + beside
        val flows = found.mapNotNull { id -> code.entryLabel(id)?.let { follow(id, it, allowed) } }
            .filter { flow -> roots.any { it in flow.reached } }.toMutableList()

        val above = roots.associateWith(::above)
        val left = roots.filter { root -> code.isMethod(root) && flows.none { root in it.reached } }.toMutableList()
        while (left.isNotEmpty()) {
            // When they all call each other there is no first one, so any will do.
            val start = left.firstOrNull { id -> left.none { it != id && it in above.getValue(id) } } ?: left.first()
            val flow = follow(start, null, allowed)
            flows += flow
            left -= flow.reached
        }
        val untested = roots.filter { root ->
            code.isMethod(root) && root !in unfinished && above.getValue(root).none { code.isTest(it) || it in unfinished }
        }
        return FoundFlows(flows, untested.toSet(), unfinished.isEmpty())
    }

    private suspend fun climb() {
        val waiting = ArrayDeque(roots)
        val prepared = mutableSetOf<String>()
        while (waiting.isNotEmpty()) {
            if (waiting.first() !in prepared) {
                val next = waiting.filter { it !in callers && !code.isTest(it) }.distinct().take(limit - callers.size)
                prepared += waiting
                code.prepareCallers(next)
            }
            val id = waiting.removeFirst()
            if (id in callers) continue
            if (callers.size >= limit) {
                unfinished += id
                continue
            }
            // What calls a test is only more tests.
            val found = if (code.isTest(id)) Callers(emptyList(), emptySet(), true) else code.callers(id)
            callers[id] = found.ids
            viaParent += found.viaParent
            if (!found.complete) unfinished += id
            waiting += found.ids
        }
    }

    private fun above(root: String): Set<String> {
        val seen = LinkedHashSet<String>()
        val waiting = ArrayDeque(callers[root].orEmpty())
        while (waiting.isNotEmpty()) {
            val id = waiting.removeFirst()
            if (seen.add(id)) waiting += callers[id].orEmpty()
        }
        return seen
    }

    private suspend fun follow(start: String, label: String?, allowed: Set<String>): FoundFlow {
        val reached = LinkedHashSet<String>()
        val conditions = LinkedHashMap<String, String>()
        val left = mutableSetOf<String>()
        // A stack rather than recursion, because call chains can be long.
        val waiting = ArrayDeque(listOf(Callee(start, null)))
        while (waiting.isNotEmpty()) {
            val next = waiting.removeLast()
            if (!reached.add(next.id)) continue
            next.context?.let { conditions[next.id] = it }
            val (follow, leave) = code.callees(next.id).filter { !code.isTest(it.id) }.partition { it.id in allowed }
            waiting += follow.filter { it.id !in reached }.asReversed()
            left += leave.map { it.id }
        }
        val steps = reached.filter(code::isMethod)
        return FoundFlow(start, label, steps, conditions.filterKeys { it in steps }, reached, left.count(code::isMethod))
    }
}
