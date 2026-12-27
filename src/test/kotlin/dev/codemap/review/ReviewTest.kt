package dev.codemap.review

import com.intellij.configurationStore.deserialize
import com.intellij.configurationStore.serialize
import dev.codemap.model.Attention
import dev.codemap.model.AttentionLevel
import dev.codemap.model.ClassKind
import dev.codemap.model.MapClass
import dev.codemap.model.MapFile
import dev.codemap.model.MapFlow
import dev.codemap.model.MapMember
import dev.codemap.model.MapModel
import dev.codemap.model.MemberKind
import dev.codemap.model.Status
import dev.codemap.ui.ReviewState
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ReviewTest {
    private val a = Reviewable("A#a()", "1", lookHard = true)
    private val b = Reviewable("A#b()", "2", lookHard = false)
    private val c = Reviewable("A#c()", "3", lookHard = true)
    private val all = listOf(a, b, c)

    @Test
    fun `the counter says how many are done and how many need a hard look`() {
        val log = ReviewLog()
        assertEquals("0 of 3 reviewed, 2 look-hard left", log.progress(all).toString())
        log.setReviewed(a, all, true)
        assertEquals("1 of 3 reviewed, 1 look-hard left", log.progress(all).toString())
        log.setReviewed(c, all, true)
        assertEquals("2 of 3 reviewed", log.progress(all).toString())
        log.setReviewed(c, all, false)
        assertFalse(log.isReviewed(c))
    }

    @Test
    fun `an edit clears only its own tick, and undoing the edit brings it back`() {
        val log = ReviewLog()
        all.forEach { log.setReviewed(it, all, true) }
        val edited = listOf(a, b.copy(hash = "2b"), c)
        assertEquals(listOf(true, false, true), edited.map(log::isReviewed))
        log.setReviewed(edited[1], edited, true)
        assertTrue(log.isReviewed(edited[1]))
        assertTrue("The staged version may still be the old one", log.isReviewed(b))
    }

    @Test
    fun `since my last review shows what is new or different and not ticked`() {
        val log = ReviewLog()
        assertFalse(log.hasStarted(all))
        log.setReviewed(a, all, true)
        assertTrue(log.hasStarted(all))
        assertEquals("What was there and not ticked is not new", emptyList<Reviewable>(), log.changedSince(all))
        val added = Reviewable("A#d()", "4", false)
        val now = listOf(a.copy(hash = "1b"), b.copy(hash = "2b"), c, added)
        assertEquals(listOf(now[0], now[1], added), log.changedSince(now))
        log.setReviewed(added, now, true)
        assertEquals("One tick does not hide the others", listOf(now[0], now[1]), log.changedSince(now))
    }

    @Test
    fun `other work has no last review`() {
        val log = ReviewLog()
        log.setReviewed(a, all, true)
        assertFalse(log.hasStarted(listOf(Reviewable("Other#x()", "9", false))))
    }

    @Test
    fun `ticks survive being saved and read again`() {
        val state = ReviewState()
        state.log.setReviewed(a, all, true)
        state.log.setReviewed(c.copy(id = "A#<T>(List<T>, \"x\")"), all, true)
        val again = ReviewState()
        again.loadState(serialize(state.state)!!.deserialize(ReviewState.Values::class.java))
        assertEquals(state.log.marks, again.log.marks)
        assertEquals(listOf(true, false, false), all.map(again.log::isReviewed))
        // Going on after a restart must not change what was loaded for others.
        again.log.setReviewed(b, all, true)
        assertFalse(state.log.isReviewed(b))
    }

    @Test
    fun `only the newest are kept`() {
        val log = ReviewLog()
        repeat(4_000) { i -> Reviewable("A#m$i()", "h", false).let { log.setReviewed(it, listOf(it), true) } }
        assertEquals(3_000, log.marks.size)
        assertTrue(log.isReviewed(Reviewable("A#m3999()", "h", false)))
        repeat(9) { log.setReviewed(a.copy(hash = "v$it"), all, true) }
        assertEquals("v4+ v5+ v6+ v7+ v8+", log.marks[a.id])
    }

    @Test
    fun `the flows with the most left to look hard at come first`() {
        fun flow(id: String, vararg steps: String) = MapFlow(id, id, steps.toList())
        val flows = listOf(flow("long", "a", "b", "x", "y"), flow("short", "a", "b"), flow("most", "a", "b", "c"), flow("one", "c"), flow("none", "x"))
        assertEquals(listOf("most" to 3, "short" to 2, "long" to 2), whereToStart(flows, setOf("a", "b", "c")).map { it.flow.id to it.left })
        assertEquals("What was reviewed no longer counts", listOf("one", "most"), whereToStart(flows, setOf("c")).map { it.flow.id })
        assertEquals(emptyList<StartHere>(), whereToStart(flows, emptySet()))
    }

    @Test
    fun `changed members and changed declarations are reviewed, a new class through its members`() {
        fun cls(id: String, status: Status) = MapClass(id, "f", name = id, kind = ClassKind.CLASS, status = status, contentHash = "h$id")
        fun member(cls: String, name: String, status: Status, hard: Boolean = false) = MapMember(
            "$cls#$name", cls, MemberKind.METHOD, name, status, Attention(AttentionLevel.LOOK_HARD, listOf("x")).takeIf { hard }, contentHash = "m",
        )
        val model = MapModel(
            files = listOf(MapFile("f", path = "f", status = Status.CHANGED)),
            classes = listOf(cls("Changed", Status.CHANGED), cls("New", Status.NEW), cls("Marker", Status.NEW), cls("Same", Status.EXISTING)),
            members = listOf(member("New", "n()", Status.NEW, hard = true), member("Same", "gone()", Status.DELETED), member("Same", "s()", Status.EXISTING)),
            edges = emptyList(),
        )
        assertEquals(
            listOf(Reviewable("Changed", "hChanged", false), Reviewable("Marker", "hMarker", false), Reviewable("New#n()", "m", true), Reviewable("Same#gone()", "deleted:m", false)),
            reviewablesOf(model),
        )
        assertEquals("From the caret nothing is reviewed", emptyList<Reviewable>(), reviewablesOf(model.copy(start = "Same#s()")))
    }
}
