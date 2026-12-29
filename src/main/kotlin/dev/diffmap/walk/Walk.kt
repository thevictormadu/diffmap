package dev.diffmap.walk

import dev.diffmap.model.MemberKind

/** What a walk needs to know about the code. Ids are those of members. */
internal interface WalkSource {
    /** Null when the member is not in the working code. */
    suspend fun callsIn(id: String): Inside?

    /** What may run when [id] is called. */
    suspend fun runs(id: String): Runs
}

/** One call in the code. More than one of [targets] when the code alone does not say which it is. */
internal class CallTo(val targets: List<Called>, val line: Int, val context: String?)

internal class Called(val id: String, val kind: MemberKind)

/** [calls] is in the order they run. [unwritten] counts the constructors that are called but that nobody wrote. */
internal class Inside(val calls: List<CallTo>, val unwritten: Int, val library: Int, val unresolved: Int)

/**
 * [hasBody] says whether the method has code of its own. [others] implement or override it. [inTests] are more of those that
 * are only tests, and [unknown] counts those without a box of their own, or above the limit.
 */
internal class Runs(val hasBody: Boolean, val others: List<String>, val inTests: Int, val unknown: Int)

/**
 * Where a walk is. [path] leads from the start to the method it is in.
 *
 * [call] is which of the caller's [of] calls led here, and [line] and [context] say where that is. All are null at the start.
 * [through] is the interface or parent method that was called, when what runs is another. [notOffered] counts what else may
 * run there but is only in tests.
 * [backIn] is the method that was returned to before this one, when the last press did that first.
 * [again] means that the method is already on the way here, so it is not gone into a second time.
 * [choice] is set while the next call may lead to several methods. The walk is then still in the caller.
 * [passed] counts the calls of this method to what is not shown, such as getters. Calls to libraries and calls that could not
 * be followed are counted too, because they are not stops.
 * [outside] counts the calls of this method to what the walk has to keep out of, and [othersOutside] what else may run there.
 */
data class Stop(
    val path: List<String>,
    val call: Int? = null, val of: Int? = null, val line: Int? = null, val context: String? = null,
    val through: String? = null, val notOffered: Int = 0,
    val backIn: String? = null,
    val again: Boolean = false,
    val choice: Choice? = null,
    val passed: Int = 0, val library: Int = 0, val unresolved: Int = 0,
    val ended: Boolean = false,
    val outside: Int = 0, val othersOutside: Int = 0,
) {
    val id: String get() = path.last()
}

/** [unknown] counts what may also run but cannot be gone into, and [outside] what the walk has to keep out of. */
data class Choice(
    val called: List<String>, val options: List<String>, val line: Int, val context: String?, val unknown: Int = 0, val notOffered: Int = 0, val outside: Int = 0,
)

/**
 * Follows the calls of a method one at a time, as a debugger would step, but only from reading the code. So it goes into every
 * branch, once into each loop, and into a lambda where it is written.
 *
 * It is always at a [stop]. Every press that changes it returns true and can be undone with [back]. A press that is cancelled
 * changes nothing, and neither does [lookAhead]. Only one may run at once. [stopsAt] says which kinds of members are stops.
 * With [within], only the members it accepts are. It may accept more later, and the next press then goes by that.
 */
class Walk private constructor(
    private val source: WalkSource, private val stopsAt: (MemberKind) -> Boolean, private val within: ((String) -> Boolean)?, start: String,
) {
    /** [next] is the number of its calls that are behind us, with those that are no stops. */
    private data class Frame(
        val id: String, val next: Int = 0, val by: CallTo? = null, val through: String? = null, val notOffered: Int = 0, val outside: Int = 0, val again: Boolean = false,
    )

    private data class State(val frames: List<Frame>, val stop: Stop)

    private val known = mutableMapOf<String, Inside>()
    private val knownRuns = mutableMapOf<String, Runs>()
    private val behind = ArrayDeque<State>()
    private var now = State(listOf(Frame(start)), Stop(listOf(start)))

    val stop: Stop get() = now.stop
    val canGoBack: Boolean get() = behind.isNotEmpty()
    val canGoOn: Boolean get() = !stop.ended && stop.choice == null

    /** Whether there is a caller to return to. */
    val canGoOut: Boolean get() = now.frames.size > 1
    val canSkip: Boolean get() = !stop.ended && (canGoOut || stop.choice != null)

    /** Into the next call, or back to the caller and into the call after this one. */
    suspend fun next(): Boolean = canGoOn && go(onFrom(now.frames, null))

    /** Past the rest of this method, or past the call that has a [Stop.choice]. */
    suspend fun skip(): Boolean = when {
        !canSkip -> false
        stop.choice != null -> go(onFrom(now.frames, null))
        else -> now.frames.dropLast(1).let { go(onFrom(it, it.last().id)) }
    }

    /** To the caller, and no further. */
    suspend fun out(): Boolean = canGoOut && returnTo(now.frames.size - 2)

    /** To a method on the way here, by its place in [Stop.path]. */
    suspend fun returnTo(place: Int): Boolean = place in 0 until now.frames.size - 1 && go(at(now.frames.take(place + 1)))

    /** Goes into one of the options of [Stop.choice]. */
    suspend fun choose(id: String): Boolean {
        val choice = stop.choice?.takeIf { id in it.options } ?: return false
        return go(into(now.frames, id, choice.called.singleOrNull()?.takeIf { it != id }, choice.notOffered, choice.outside))
    }

    fun back(): Boolean {
        now = behind.removeLastOrNull() ?: return false
        return true
    }

    /**
     * Where [next] would lead, or each of the first options of a choice. Everything these need is known afterwards, so that
     * the press itself is quick.
     */
    suspend fun lookAhead(): List<Stop> {
        val choice = stop.choice
        return when {
            stop.ended -> emptyList()
            choice == null -> listOf(onFrom(now.frames, null).stop)
            else -> choice.options.take(MAX_AHEAD).map { into(now.frames, it, null, 0, 0).stop }
        }
    }

    /** Runs [presses], and undoes them unless they say to keep what they did, also when they are cancelled. */
    suspend fun attempt(presses: suspend Walk.(keep: () -> Unit) -> Unit) {
        val before = now
        val behindBefore = behind.toList()
        var kept = false
        try {
            presses { kept = true }
        } finally {
            if (!kept) {
                now = before
                behind.clear()
                behind.addAll(behindBefore)
            }
        }
    }

    private fun go(to: State): Boolean {
        behind.addLast(now)
        now = to
        return true
    }

    private suspend fun inside(frame: Frame): Inside = if (frame.again) NOTHING else insideOf(frame.id)
    private suspend fun insideOf(id: String) = known[id] ?: (source.callsIn(id) ?: NOTHING).also { known[id] = it }

    private suspend fun runsOf(id: String) = knownRuns[id] ?: source.runs(id).also { knownRuns[id] = it }

    private fun isWithin(id: String) = within?.invoke(id) != false
    private fun CallTo.shown() = targets.filter { stopsAt(it.kind) }
    private fun CallTo.stops() = shown().filter { isWithin(it.id) }
    private fun List<CallTo>.countStops() = count { it.stops().isNotEmpty() }

    private suspend fun at(frames: List<Frame>, backIn: String? = null, choice: Choice? = null, ended: Boolean = false): State {
        val frame = frames.last()
        val inside = inside(frame)
        val caller = frames.getOrNull(frames.size - 2)
        val beside = caller?.let { inside(it).calls }
        val shown = inside.calls.filter { it.shown().isNotEmpty() }
        return State(
            frames,
            Stop(
                frames.map { it.id }, beside?.take(caller.next)?.countStops(), beside?.countStops(), frame.by?.line, frame.by?.context, frame.through, frame.notOffered, backIn, frame.again, choice,
                inside.calls.size - shown.size + inside.unwritten, inside.library, inside.unresolved, ended,
                shown.size - shown.countStops(), frame.outside,
            ),
        )
    }

    /** [returned] is the caller that was already gone back to. */
    private suspend fun onFrom(from: List<Frame>, returned: String?): State {
        var frames = from
        var backIn = returned
        while (true) {
            val frame = frames.last()
            val calls = inside(frame).calls
            val next = (frame.next until calls.size).firstOrNull { calls[it].stops().isNotEmpty() }
            if (next != null) return follow(frames.dropLast(1) + frame.copy(next = next + 1), calls[next], backIn)
            if (frames.size == 1) return at(frames, backIn, ended = true)
            frames = frames.dropLast(1)
            backIn = frames.last().id
        }
    }

    /** [frames] already counts [call] as behind us. */
    private suspend fun follow(frames: List<Frame>, call: CallTo, backIn: String?): State {
        val called = call.stops().map { it.id }.distinct()
        val options = LinkedHashSet<String>()
        var unknown = 0
        var inTests = 0
        var outside = 0
        for (id in called) {
            val runs = runsOf(id)
            // `super.save()` always runs the parent's method, although the caller overrides it.
            val passedUp = frames.last().id in runs.others && runs.hasBody
            if (runs.hasBody) options += id
            if (passedUp) continue
            val (kept, left) = runs.others.partition(::isWithin)
            options += kept
            outside += left.size
            // These have no box, so they cannot be part of what the walk stays within.
            if (within == null) unknown += runs.unknown else outside += runs.unknown
            inTests += runs.inTests
        }
        // Without any code to go into, such as a repository that a framework writes, the method itself is the stop.
        if (options.isEmpty()) options += called
        if (options.size > 1 || unknown > 0) return at(frames, backIn, Choice(called, options.toList(), call.line, call.context, unknown, inTests, outside))
        val only = options.single()
        return into(frames, only, called.single().takeIf { it != only }, inTests, outside, backIn)
    }

    private suspend fun into(frames: List<Frame>, id: String, through: String?, notOffered: Int, outside: Int, backIn: String? = null): State {
        val caller = frames.last()
        val by = inside(caller).calls[caller.next - 1]
        return at(frames + Frame(id, 0, by, through, notOffered, outside, frames.any { it.id == id }), backIn)
    }

    internal companion object {
        private val NOTHING = Inside(emptyList(), 0, 0, 0)
        private const val MAX_AHEAD = 5

        /** Null when the member is not in the working code, as when it was deleted. */
        suspend fun from(start: String, source: WalkSource, stopsAt: (MemberKind) -> Boolean, within: ((String) -> Boolean)? = null): Walk? {
            val inside = source.callsIn(start) ?: return null
            return Walk(source, stopsAt, within, start).apply {
                known[start] = inside
                now = at(now.frames)
            }
        }
    }
}
