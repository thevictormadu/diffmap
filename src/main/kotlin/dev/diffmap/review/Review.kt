package dev.diffmap.review

import dev.diffmap.model.AttentionLevel
import dev.diffmap.model.MapFlow
import dev.diffmap.model.MapModel
import dev.diffmap.model.Status

/** One change to look at: a member, or a class whose own declaration changed. [hash] changes when its code does. */
data class Reviewable(val id: String, val hash: String, val lookHard: Boolean)

/** Everything a map of changes asks the developer to review. A map from the caret asks for nothing. */
fun reviewablesOf(model: MapModel): List<Reviewable> {
    if (model.start != null) return emptyList()
    val filled = model.members.map { it.classId }.toSet()
    // The code of a new class is in its members. Without any, the class itself is what there is to look at.
    val classes = model.classes.filter { it.status == Status.CHANGED || it.status != Status.EXISTING && it.id !in filled }
        .map { Reviewable(it.id, hashOf(it.status, it.contentHash), it.attention?.level == AttentionLevel.LOOK_HARD) }
    val members = model.members.filter { it.status != Status.EXISTING }
        .map { Reviewable(it.id, hashOf(it.status, it.contentHash), it.attention?.level == AttentionLevel.LOOK_HARD) }
    return classes + members
}

/** Agreeing to code is not agreeing to delete the same code. */
private fun hashOf(status: Status, hash: String) = if (status == Status.DELETED) "deleted:$hash" else hash

/** A flow to begin a review with, and how many of its steps are [left] to look hard at. */
data class StartHere(val flow: MapFlow, val left: Int)

/** How many flows are suggested, so that a suggestion does not become a list of its own. */
private const val MAX_SUGGESTED = 3

/** The flows that hold the most of what is [left] to look hard at. Of two with as many, the shorter one is quicker to review. */
fun whereToStart(flows: List<MapFlow>, left: Set<String>): List<StartHere> =
    flows.map { flow -> StartHere(flow, flow.steps.count { it in left }) }.filter { it.left > 0 }
        .sortedWith(compareByDescending<StartHere> { it.left }.thenBy { it.flow.steps.size }).take(MAX_SUGGESTED)

data class ReviewProgress(val total: Int, val done: Int, val lookHardLeft: Int) {
    val short get() = "$done of $total"
    override fun toString() = "$short reviewed" + if (lookHardLeft > 0) ", $lookHardLeft look-hard left" else ""
}

/**
 * What was reviewed, by the hash of the code and not by where that code is. So a tick stays when a change is staged or
 * committed, is gone when the code changes, and is back when the code is changed back.
 *
 * A change can also be only seen: it was on the map when the first tick was made. [changedSince] leaves those out.
 */
class ReviewLog(marks: Map<String, String> = emptyMap()) {
    /** For each id the latest hashes, as `hash+` when reviewed and `hash-` when only seen. Never changed in place, because it is saved from another thread. */
    @Volatile
    var marks: Map<String, String> = marks
        private set

    private fun marksOf(id: String) = marks[id]?.split(' ').orEmpty()

    fun isReviewed(what: Reviewable) = "${what.hash}+" in marksOf(what.id)

    fun progress(all: Collection<Reviewable>): ReviewProgress {
        val left = all.filterNot(::isReviewed)
        return ReviewProgress(all.size, all.size - left.size, left.count { it.lookHard })
    }

    /** Whether any of these was on the map when something was ticked. Without that there is no last review to compare with. */
    fun hasStarted(all: Collection<Reviewable>) = all.any { it.id in marks }

    /**
     * What is new or different since the review of these changes began, and not ticked yet. Something edited later stays
     * here until it is ticked itself, however many others are ticked in the meantime.
     */
    fun changedSince(all: Collection<Reviewable>) = all.filter { what -> marksOf(what.id).none { it.dropLast(1) == what.hash } }

    /** [all] is the map that [what] was ticked on. */
    fun setReviewed(what: Reviewable, all: Collection<Reviewable>, reviewed: Boolean) {
        val next = LinkedHashMap(marks)
        fun mark(one: Reviewable, sign: Char) {
            val others = next.remove(one.id)?.split(' ').orEmpty().filter { it.dropLast(1) != one.hash }
            next[one.id] = (others + "${one.hash}$sign").takeLast(MAX_VERSIONS).joinToString(" ")
        }
        if (reviewed && !hasStarted(all)) all.forEach { mark(it, '-') }
        mark(what, if (reviewed) '+' else '-')
        while (next.size > MAX_IDS) next.remove(next.keys.first())
        marks = next
    }

    private companion object {
        const val MAX_VERSIONS = 5
        const val MAX_IDS = 3_000
    }
}
