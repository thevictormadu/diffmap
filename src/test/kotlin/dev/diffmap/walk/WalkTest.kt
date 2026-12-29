package dev.diffmap.walk

import dev.diffmap.model.MemberKind
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** One line for each stop, further in for each call, until the end. [pick] answers when there is a choice. */
internal suspend fun Walk.describe(pick: (Choice) -> String = { it.options.first() }): List<String> {
    fun name(id: String) = id.substringBefore('#').substringAfterLast('.') + "#" + id.substringAfter('#').substringBefore('(')
    val lines = mutableListOf<String>()
    while (!stop.ended) {
        val choice = stop.choice
        if (choice != null) {
            lines += "  ".repeat(stop.path.size) + "? " + choice.options.joinToString(" | ", transform = ::name) + if (choice.unknown > 0) " and ${choice.unknown} more" else ""
            check(choose(pick(choice)))
            continue
        }
        val notes = listOfNotNull(
            stop.call?.let { "$it/${stop.of}" }, stop.context, stop.through?.let { "through ${name(it)}" }, "again".takeIf { stop.again },
            stop.passed.takeIf { it > 0 }?.let { "passed $it" }, stop.notOffered.takeIf { it > 0 }?.let { "$it in tests" },
        )
        lines += "  ".repeat(stop.path.size - 1) + (listOf(name(stop.id)) + notes).joinToString(", ")
        check(lines.size < 100)
        check(next())
    }
    return lines
}

class WalkTest {
    /** `a: b c?if d|e` calls b, then c in a condition, then d or e. A name that starts with `get` is a getter. */
    private class Code(vararg lines: String) : WalkSource {
        private val calls = lines.associate { line -> line.substringBefore(':') to line.substringAfter(':').split(' ').filter { it.isNotEmpty() } }
        val runs = mutableMapOf<String, Runs>()
        var asked = 0
        var broken = false

        override suspend fun callsIn(id: String): Inside? {
            asked++
            if (broken) throw CancellationException()
            return Inside(
                calls[id]?.mapIndexed { i, word ->
                    CallTo(word.substringBefore('?').split('|').map { Called(it, if (it.startsWith("get")) MemberKind.PROPERTY else MemberKind.METHOD) }, i + 1, word.substringAfter('?', "").ifEmpty { null })
                } ?: return null,
                0, 0, 0,
            )
        }

        override suspend fun runs(id: String) = runs[id] ?: Runs(true, emptyList(), 0, 0)
    }

    private fun Code.from(start: String, stopsAt: (MemberKind) -> Boolean = { it == MemberKind.METHOD }) = runBlocking { Walk.from(start, this@from, stopsAt)!! }
    private fun Code.within(vararg ids: String) = ids.toMutableSet().let { kept ->
        kept to runBlocking { Walk.from("a", this@within, { it == MemberKind.METHOD }, { it in kept })!! }
    }
    private fun Walk.presses(vararg presses: String): String = runBlocking {
        presses.forEach { press ->
            when (press) {
                "next" -> next()
                "skip" -> skip()
                "out" -> out()
                "back" -> back()
                else -> choose(press)
            }
        }
        stop.path.joinToString(" > ") + (stop.backIn?.let { " (back in $it)" } ?: "") + (if (stop.choice != null) " ?" else "") + if (stop.ended) " end" else ""
    }

    @Test
    fun `next goes in, and back to the caller and on when a method is done`() {
        val walk = Code("a:b e", "b:c d", "c:", "d:", "e:").from("a")
        assertEquals("a > b", walk.presses("next"))
        assertEquals("a > b > c", walk.presses("next"))
        assertEquals("a > b > d (back in b)", walk.presses("next"))
        assertEquals("a > e (back in a)", walk.presses("next"))
        assertEquals("a (back in a) end", walk.presses("next"))
        assertEquals("nothing comes after the end", "a (back in a) end", walk.presses("next", "skip", "out"))
        assertEquals("a > b > c", walk.presses("back", "back", "back"))
        assertEquals("a", walk.presses("back", "back", "back"))
    }

    @Test
    fun `skip leaves out the rest of a method and out stops in its caller`() {
        val code = Code("a:b e", "b:c d", "c:", "d:", "e:")
        assertEquals("a > e (back in a)", code.from("a").presses("next", "skip"))
        assertEquals("a > b > d (back in b)", code.from("a").presses("next", "next", "skip"))
        assertEquals("a > b", code.from("a").presses("next", "next", "out"))
        assertEquals("the walk goes on after the call it came out of", "a > b > d", code.from("a").presses("next", "next", "out", "next"))
        val start = code.from("a")
        assertFalse(start.canGoOut || start.canSkip || start.canGoBack)
        assertEquals("a", start.presses("skip", "out"))
    }

    @Test
    fun `a method that is called twice is gone into twice`() =
        assertEquals(listOf("a#a", "  b#b, 1/3", "  c#c, 2/3", "  b#b, 3/3, if"), runBlocking { Code("a:b c b?if", "b:", "c:").from("a").describe() })

    @Test
    fun `recursion is a stop that is not gone into again`() {
        val code = Code("a:b", "b:c a?if", "c:b", "d:")
        assertEquals(listOf("a#a", "  b#b, 1/1", "    c#c, 1/2", "      b#b, 1/1, again", "    a#a, 2/2, if, again"), runBlocking { code.from("a").describe() })
    }

    @Test
    fun `what is not shown is passed and counted`() {
        val code = Code("a:getX b getX", "b:getY", "getX:c", "getY:", "c:")
        assertEquals(listOf("a#a, passed 2", "  b#b, 1/1, passed 1"), runBlocking { code.from("a").describe() })
        assertEquals(6, runBlocking { code.from("a") { true }.describe() }.size - 1)
    }

    @Test
    fun `an interface leads to its only implementation and asks when there are several`() {
        val code = Code("a:i b", "i:", "x:c", "y:", "b:", "c:")
        code.runs["i"] = Runs(false, listOf("x"), 1, 0)
        assertEquals(listOf("a#a", "  x#x, 1/2, through i#i, 1 in tests", "    c#c, 1/1", "  b#b, 2/2"), runBlocking { code.from("a").describe() })

        code.runs["i"] = Runs(false, listOf("x", "y"), 0, 0)
        val walk = code.from("a")
        assertEquals("a ?", walk.presses("next"))
        assertFalse(walk.canGoOn)
        assertEquals("only what is offered can be chosen", "a ?", walk.presses("next", "b"))
        assertEquals("a > x", walk.presses("x"))
        assertEquals("i", walk.stop.through)
        assertEquals("a > y", walk.presses("back", "y"))
        assertEquals("the call itself can be skipped", "a > b", walk.presses("back", "skip"))

        code.runs["i"] = Runs(false, listOf("x"), 0, 2)
        assertEquals("one of several is never picked silently", "a ?", code.from("a").presses("next"))
        code.runs["i"] = Runs(false, emptyList(), 0, 0)
        assertEquals("a > i", code.from("a").presses("next"))
    }

    @Test
    fun `within a flow only its methods are stops, and the rest is counted`() {
        val (_, walk) = Code("a:x b getX c", "b:x", "c:", "x:c").within("a", "b", "c")
        assertEquals(1, walk.stop.outside)
        assertEquals("a getter is not one of them", 1, walk.stop.passed)
        assertEquals("a > b", walk.presses("next"))
        assertEquals(listOf<Any?>(1, 2, 1), walk.stop.run { listOf(call, of, outside) })
        assertEquals("a > c (back in a)", walk.presses("next"))
        assertEquals(listOf<Any?>(2, 2, 0), walk.stop.run { listOf(call, of, outside) })
        assertEquals("a (back in a) end", walk.presses("next"))
    }

    @Test
    fun `what is added to the flow during a walk is a stop from then on`() {
        val (kept, walk) = Code("a:x b y c", "b:", "c:", "x:", "y:").within("a", "b", "c")
        assertEquals("a > b", walk.presses("next"))
        kept += listOf("x", "y")
        assertEquals("a > y (back in a)", walk.presses("next"))
        assertEquals(listOf<Any?>(3, 4), walk.stop.run { listOf(call, of) })
        assertEquals("a > c (back in a)", walk.presses("next"))
    }

    @Test
    fun `within a flow an interface leads only to what is in it`() {
        val code = Code("a:i b", "i:", "x:", "y:", "b:")
        code.runs["i"] = Runs(false, listOf("x", "y"), 0, 1)
        val none = code.within("a", "i", "b").second
        assertEquals("a > i", none.presses("next"))
        assertEquals(3, none.stop.othersOutside)
        val one = code.within("a", "i", "x", "b").second
        assertEquals("a > x", one.presses("next"))
        assertEquals("i", one.stop.through)
        assertEquals(2, one.stop.othersOutside)
        val both = code.within("a", "i", "x", "y", "b").second
        assertEquals("a ?", both.presses("next"))
        assertEquals(listOf<Any?>(0, 1), both.stop.choice!!.run { listOf(unknown, outside) })
    }

    @Test
    fun `a method that is overridden is an option itself, but not for super`() {
        val code = Code("a:p", "p:", "q:p")
        code.runs["p"] = Runs(true, listOf("q"), 0, 0)
        val walk = code.from("a")
        walk.presses("next")
        assertEquals(listOf("p", "q"), walk.stop.choice!!.options)
        assertEquals("a > q > p", walk.presses("q", "next"))
    }

    @Test
    fun `a call that may go to several methods asks`() {
        val walk = Code("a:b|c d", "b:", "c:", "d:").from("a")
        walk.presses("next")
        assertEquals(Choice(listOf("b", "c"), listOf("b", "c"), 1, null), walk.stop.choice)
        assertEquals("a > c", walk.presses("c"))
        assertNull(walk.stop.through)
        assertEquals("a > d (back in a)", walk.presses("next"))
    }

    @Test
    fun `a method on the way can be returned to`() {
        val walk = Code("a:b e", "b:c d", "c:", "d:", "e:").from("a")
        walk.presses("next", "next")
        assertTrue(runBlocking { walk.returnTo(0) })
        assertEquals("a > e", walk.presses("next"))
        assertEquals("a > b > c", walk.presses("back", "back"))
    }

    @Test
    fun `a press that is cancelled changes nothing`() {
        val code = Code("a:b", "b:c", "c:")
        val walk = code.from("a")
        code.broken = true
        assertTrue(runCatching { runBlocking { walk.next() } }.exceptionOrNull() is CancellationException)
        code.broken = false
        assertFalse(walk.canGoBack)
        assertEquals("a > b", walk.presses("next"))
        val asked = code.asked
        walk.presses("back", "next")
        assertEquals("what is known is not looked up again", asked, code.asked)
    }

    @Test
    fun `looking ahead makes the next press quick, and changes nothing`() {
        val code = Code("a:x", "x:", "y:z", "z:").apply { runs["x"] = Runs(false, listOf("y", "z"), 0, 0) }
        val walk = code.from("a")
        assertEquals(listOf(listOf("a")), runBlocking { walk.lookAhead() }.map { it.path })
        assertEquals("a", walk.presses())
        assertFalse(walk.canGoBack)
        var asked = code.asked
        assertEquals("a ?", walk.presses("next"))
        assertEquals("the press asked for nothing more", asked, code.asked)
        assertEquals("each option", listOf(listOf("a", "y"), listOf("a", "z")), runBlocking { walk.lookAhead() }.map { it.path })
        asked = code.asked
        assertEquals("a > y", walk.presses("y"))
        assertEquals(asked, code.asked)
        assertEquals("a (back in a) end", walk.presses("next", "next", "next"))
        assertEquals(emptyList<Stop>(), runBlocking { walk.lookAhead() })
    }

    @Test
    fun `presses that were not shown are undone`() {
        val walk = Code("a:b", "b:c", "c:").from("a")
        assertEquals("a > b", walk.presses("next"))
        runBlocking { walk.attempt { next() } }
        assertEquals("a > b", walk.presses())
        runCatching { runBlocking { walk.attempt { back(); throw CancellationException() } } }
        assertEquals("a > b", walk.presses())
        assertTrue(walk.canGoBack)
        runCatching { runBlocking { walk.attempt { keep -> next(); keep(); throw CancellationException() } } }
        assertEquals("what is on the screen stays", "a > b > c", walk.presses())
        assertEquals("a", walk.presses("back", "back"))
    }

    @Test
    fun `there is no walk from what is gone`() = assertNull(runBlocking { Walk.from("a", Code(), { true }) })
}
