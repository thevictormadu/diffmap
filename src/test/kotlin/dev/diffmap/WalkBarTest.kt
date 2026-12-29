package dev.diffmap

import dev.diffmap.ui.StatusLine
import dev.diffmap.ui.brief
import dev.diffmap.ui.crumbs
import dev.diffmap.ui.describe
import dev.diffmap.ui.inShort
import dev.diffmap.walk.Choice
import dev.diffmap.walk.Stop
import org.junit.Assert.assertEquals
import org.junit.Test
import java.awt.event.MouseEvent

class WalkBarTest {
    private fun text(stop: Stop) = describe(stop) { it }

    @Test
    fun `the bar says where the walk is and what it did not go into`() {
        assertEquals("Start · Likely path, from code", text(Stop(listOf("Api.create"))))
        assertEquals(
            "Call 4 of 6 · in a lambda · line 12 · through Repo.save · 1 more only in tests · not gone into here: 2 calls to what the view hides, 1 library call, 3 unresolved calls · Likely path, from code",
            text(Stop(listOf("Api.create", "Jdbc.save"), 4, 6, 12, "in a lambda", "Repo.save", 1, passed = 2, library = 1, unresolved = 3)),
        )
        assertEquals(
            "Call 1 of 2 · through Repo.save · 3 more outside this flow · not gone into here: 2 calls outside this flow · Likely path, from code",
            text(Stop(listOf("Api.create", "Jdbc.save"), 1, 2, through = "Repo.save", outside = 2, othersOutside = 3)),
        )
        assertEquals("Back in create · call 2 of 2 · Likely path, from code", text(Stop(listOf("Api.create", "Mail.send"), 2, 2, backIn = "Api.create")))
        assertEquals(
            "Call 1 of 1 · already on the way here, so not gone into again · Likely path, from code",
            text(Stop(listOf("Tree.depth", "Tree.depth"), 1, 1, again = true)),
        )
        assertEquals("The end: every call from Api.create has been walked · Likely path, from code", text(Stop(listOf("Api.create"), ended = true)))
    }

    @Test
    fun `it asks which one runs, and counts those it cannot offer`() {
        val choice = Choice(listOf("Payment.pay"), listOf("Card.pay", "Bank.pay"), 21, "loop", unknown = 2, notOffered = 1)
        assertEquals(
            "Which one runs for Payment.pay? · loop · line 21 · 2 more cannot be shown · 1 more only in tests · Likely path, from code",
            text(Stop(listOf("Api.create"), choice = choice)),
        )
    }

    @Test
    fun `the map has room for the main thing only`() {
        fun short(stop: Stop) = inShort(stop) { it }
        assertEquals("Start", short(Stop(listOf("Api.create"), passed = 3)))
        assertEquals("Back in create · call 4 of 6 · in a lambda", short(Stop(listOf("Api.create", "Jdbc.save"), 4, 6, 12, "in a lambda", "Repo.save", 1, "Api.create", library = 1)))
        assertEquals("Call 1 of 1 · already on the way", short(Stop(listOf("Tree.depth", "Tree.depth"), 1, 1, again = true)))
        assertEquals("Which pay runs?", short(Stop(listOf("Api.create"), choice = Choice(listOf("Payment.pay()"), listOf("Card.pay()"), 21, null))))
        assertEquals("The end", short(Stop(listOf("Api.create"), ended = true)))
    }

    @Test
    fun `the status is one line, and a click opens the rest`() {
        val line = StatusLine()
        line.show(listOf("18 methods shown", "199 hidden"), listOf("18 methods shown", "10 constructors, 189 fields off"))
        assertEquals("18 methods shown · 199 hidden", line.text)
        assertEquals("<html>18 methods shown<br>10 constructors, 189 fields off<br><br>Click to keep this open</html>", line.toolTipText)
        assertEquals("18 methods shown · 10 constructors, 189 fields off", line.accessibleContext.accessibleDescription)
        val click = MouseEvent(line, MouseEvent.MOUSE_CLICKED, 0, 0, 1, 1, 1, false)
        line.dispatchEvent(click)
        assertEquals("18 methods shown · 10 constructors, 189 fields off", line.text)
        line.dispatchEvent(click)
        assertEquals("18 methods shown · 199 hidden", line.text)
        line.show(emptyList(), emptyList())
        assertEquals(null, line.toolTipText)
    }

    @Test
    fun `the way is told in short names`() {
        assertEquals(listOf("create", "euros", "load", "GET /v1.0/books"), listOf("OrderController.create()", "Long.euros", "load()", "GET /v1.0/books").map(::brief))
    }

    @Test
    fun `a long way keeps its start and its last methods, and counts the rest`() {
        assertEquals(listOf(listOf(0), listOf(1), listOf(2)), crumbs(3))
        assertEquals(7, crumbs(7).size)
        assertEquals(listOf(listOf(0), listOf(1, 2, 3, 4, 5), listOf(6), listOf(7), listOf(8), listOf(9)), crumbs(10))
    }
}
