package dev.diffmap

import dev.diffmap.explain.Explanation
import dev.diffmap.explain.Found
import dev.diffmap.model.Attention
import dev.diffmap.model.AttentionLevel
import dev.diffmap.model.CallSite
import dev.diffmap.model.Certainty
import dev.diffmap.model.ClassKind
import dev.diffmap.model.EdgeKind
import dev.diffmap.model.MapClass
import dev.diffmap.model.MapEdge
import dev.diffmap.model.GroupKind
import dev.diffmap.model.MapFile
import dev.diffmap.model.MapGroup
import dev.diffmap.model.MapFlow
import dev.diffmap.model.MapMember
import dev.diffmap.model.MapModel
import dev.diffmap.model.MemberKind
import dev.diffmap.model.MemberKind.CONSTRUCTOR
import dev.diffmap.model.MemberKind.FIELD
import dev.diffmap.model.MemberKind.METHOD
import dev.diffmap.model.MemberKind.PROPERTY
import dev.diffmap.model.Status
import dev.diffmap.model.UnresolvedCall
import dev.diffmap.view.Around
import dev.diffmap.view.PictureEdge
import dev.diffmap.view.GroupBy
import dev.diffmap.view.Grouping
import dev.diffmap.view.PictureExplanation
import dev.diffmap.view.MAX_ARROWS
import dev.diffmap.view.Projection
import dev.diffmap.view.TESTS_GROUP
import dev.diffmap.view.Toggles
import dev.diffmap.view.ViewOptions
import dev.diffmap.view.WalkOnMap
import dev.diffmap.view.PictureWalk
import dev.diffmap.view.collapsedAfterRefresh
import dev.diffmap.view.deletedRow
import dev.diffmap.view.initiallyCollapsed
import dev.diffmap.view.project
import dev.diffmap.view.unchangedRow
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** What is drawn for a map and a set of view choices. */
class ProjectionTest {
    private val model = MapModel(
        files = listOf(
            file("a/Api.java", "shop.order.web"), file("a/Order.java", "shop.order"),
            file("b/Pay.java", "shop.payment", module = "pay"), file("t/ApiTest.java", "shop.order.web", test = true),
        ),
        classes = listOf(cls("Api"), cls("Order"), cls("Pay"), cls("ApiTest")),
        members = listOf(
            member("Api#run()", METHOD, Status.CHANGED), member("Api#list()", METHOD),
            member("Order#Order()", CONSTRUCTOR, Status.NEW), member("Order#total", FIELD, Status.CHANGED), member("Order#id", FIELD, Status.CHANGED),
            member("Order#property:total", PROPERTY), member("Order#close()", METHOD),
            member("Pay#pay()", METHOD, Status.CHANGED), member("ApiTest#runs()", METHOD),
        ),
        edges = listOf(
            edge("Api#run()", "Order#Order()", EdgeKind.CREATES), edge("Api#run()", "Order#total", EdgeKind.READS),
            edge("Api#run()", "Order#total", EdgeKind.WRITES), edge("Api#run()", "Order#property:total"),
            edge("Api#run()", "Order#close()"), edge("Api#run()", "Pay#pay()"),
            edge("Api#list()", "Api#run()"), edge("ApiTest#runs()", "Api#run()"),
        ),
        unresolved = listOf(UnresolvedCall("Api#run()", "f.apply(x)", 9)),
        otherChangedFiles = 2,
        languages = listOf("Java"),
    )

    private fun withDeleted(n: Int) = model.copy(
        members = (1..n).map { member("Pay#gone$it()", METHOD, Status.DELETED).copy(attention = Attention(AttentionLevel.LOOK_HARD, listOf("Method deleted"))) } + model.members,
    )

    @Test
    fun `deleted methods share one row that says how many it holds, and opens`() {
        val ids = { p: Projection -> p.picture.members.filter { it.classId == "Pay" }.map { it.id } }
        val one = project(withDeleted(1), ViewOptions())
        assertEquals("One needs as much room as the row would", listOf("Pay#gone1()", "Pay#pay()"), ids(one))
        assertFalse("folded" in one.summary)

        val folded = project(withDeleted(3), ViewOptions(), { if (it == "Pay#gone2()") true else false })
        assertEquals(listOf("Pay#pay()", deletedRow("Pay")), ids(folded))
        val row = folded.picture.members.single { it.folded != null }
        assertEquals("3 deleted methods", row.label)
        assertEquals(true, row.folded)
        assertEquals(listOf("1 of 3 reviewed", "3 to look hard at"), row.tags.map { it.text })
        assertTrue("The row names them on hover", listOf("gone1()", "gone2()", "gone3()").all { it in row.tooltip })
        assertTrue(folded.summary, "3 deleted methods folded" in folded.summary)

        val open = project(withDeleted(3), ViewOptions(unfolded = setOf(deletedRow("Pay"))))
        assertEquals(listOf("Pay#pay()", deletedRow("Pay"), "Pay#gone1()", "Pay#gone2()", "Pay#gone3()"), ids(open))
        assertEquals(false, open.picture.members.single { it.folded != null }.folded)
        assertFalse("folded" in open.summary)

        val collapsed = project(withDeleted(3), ViewOptions(collapsed = setOf("b/Pay.java")))
        assertTrue("A collapsed file counts them itself", collapsed.picture.members.none { it.folded != null } && "folded" !in collapsed.summary)
    }

    @Test
    fun `an arrow to a folded method ends at its row, and still counts as one from file to file`() {
        val called = withDeleted(2).let { it.copy(edges = it.edges + edge("Api#run()", "Pay#gone1()") + edge("Pay#gone1()", "Pay#gone2()")) }
        val picture = project(called, ViewOptions()).picture
        assertTrue(picture.edges.any { it.from == "Api#run()" && it.to == deletedRow("Pay") })
        assertTrue("A call between two in the row has nowhere to go", picture.edges.none { it.from == deletedRow("Pay") })
    }

    @Test
    fun `since my last review shows those changes with one step around them, and counts the rest`() {
        val all = project(model, ViewOptions(tests = true, unchangedMethods = true))
        val since = project(model, ViewOptions(tests = true, unchangedMethods = true, since = setOf("Pay#pay()")))
        assertEquals(listOf("Api#run()", "Pay#pay()"), since.picture.members.map { it.id })
        assertEquals(listOf("Api#run() -> Pay#pay()"), since.picture.edges.map { it.id })
        assertEquals(listOf("a/Api.java", "b/Pay.java"), since.picture.files.map { it.name }.map { name -> model.files.single { it.name == name }.path })
        assertTrue(all.picture.members.size > 2)
        // Order(), total and id were changed. list(), property:total, close() and runs() were not.
        assertTrue(since.summary, "3 changes from before your last review off · 4 unchanged members off" in since.summary)
        val flowToo = project(model.copy(flows = listOf(flow)), ViewOptions(since = setOf("Pay#pay()"), flow = "w"))
        assertTrue("A chosen flow stays complete", flowToo.picture.members.map { it.id }.containsAll(flow.steps))
    }

    private val asked = model.copy(members = model.members.map { if (it.id == "Api#run()") it.copy(calleesShown = true, callersShown = true, callerCount = 2) else it })
    private fun Projection.run() = picture.members.single { it.id == "Api#run()" }
    private fun Projection.ids() = picture.members.map { it.id }.toSet()

    @Test
    fun `a method says what the view hides next to it, and shows only that when asked`() {
        val plain = project(asked, ViewOptions())
        val calls = plain.run().hiddenCallees!!
        assertEquals("2 hidden", calls.label)
        assertEquals("Calls 1 field and 1 property, hidden in View", calls.text)
        assertEquals("The constructor is not hidden, because its arrow ends at its class", listOf("Order.total", "Order.total"), calls.groups.flatMap { it.names })
        assertEquals(listOf("1 field and 1 property" to "hidden in View"), calls.groups.map { it.what to it.why })
        assertEquals(2, calls.count)
        assertNull(plain.run().hiddenCallers)
        assertTrue(plain.summary, "1 constructor, 2 fields, 1 property off" in plain.summary)

        val around = Around("Api#run()", callers = false)
        val shown = project(asked, ViewOptions(revealed = mapOf(around to plain.hidden.getValue(around).toSet())))
        assertEquals(setOf("Order#total", "Order#property:total"), shown.ids() - plain.ids())
        assertTrue("Order#id is not next to the method", "Order#id" !in shown.ids())
        assertTrue(shown.picture.edges.map { it.id }.containsAll(listOf("Api#run() -> Order#total", "Api#run() -> Order#property:total")))
        assertTrue(shown.summary, "1 constructor, 1 field off" in shown.summary)
        assertEquals("Hide 2", shown.run().hiddenCallees!!.label)
        assertTrue(shown.run().hiddenCallees!!.shown)

        val all = Toggles(constructors = true, fields = true, accessors = true)
        assertNull("The view shows them by now", project(asked, ViewOptions(all, revealed = mapOf(around to setOf("Order#total")))).run().hiddenCallees)
    }

    @Test
    fun `a walk shows where it is, whatever the view hides, and leaves the view as it was`() {
        val pay = model.files.single { it.path == "b/Pay.java" }
        val model = model.copy(files = model.files.map { it.copy(groupId = it.path.substringBefore('/')) }, groups = model.files.map { it.path.substringBefore('/') }.distinct().map { MapGroup(it, it, GroupKind.PACKAGE) })
        for (options in listOf(ViewOptions(collapsed = setOf(pay.id)), ViewOptions(collapsed = setOf("b")), ViewOptions(since = setOf("Order#id")), ViewOptions(unchangedMethods = false))) {
            val before = project(model, options)
            val hop = "Api#run()" to "Pay#pay()"
            val walked = project(model, options.copy(walk = WalkOnMap(setOf(hop.first, hop.second), hop.toList(), setOf(hop))))
            assertTrue("$options", walked.ids().containsAll(hop.toList()))
            assertEquals(PictureWalk(hop.toList(), listOf("Api#run() -> Pay#pay()")), walked.picture.walk)
            assertEquals(before.picture, project(model, options.copy(walk = null)).picture)
        }
        val row = project(hub(5), ViewOptions())
        assertFalse("Util#u4()" in row.ids())
        val unfolded = project(hub(5), ViewOptions(walk = WalkOnMap(setOf("Util#u4()"), listOf("Util#u4()"), emptySet())))
        assertEquals("Only the method that was walked to leaves the row", setOf("Util#u4()"), unfolded.ids() - row.ids())
        assertTrue(unchangedRow("Util") in unfolded.ids())
    }

    @Test
    fun `the short status counts everything hidden, whatever hides it`() {
        val every = Toggles(constructors = true, fields = true, accessors = true)
        for (options in listOf(ViewOptions(), ViewOptions(every), ViewOptions(tests = false), ViewOptions(unchangedMethods = false), ViewOptions(since = setOf("Pay#pay()")), ViewOptions(collapsed = setOf(model.files.first().id)))) {
            val drawn = project(model, options)
            val rows = drawn.ids().count { id -> model.members.any { it.id == id } }
            val hidden = Regex("(\\d+) hidden").find(drawn.short)?.groupValues?.get(1)?.toInt() ?: 0
            assertEquals(drawn.short, model.members.size, rows + hidden)
        }
        val more = project(model.copy(otherChangedFiles = 2), ViewOptions()).short
        assertTrue(more, more.endsWith("2 files not read"))
    }

    @Test
    fun `each thing that hides a neighbour is named`() {
        fun callers(options: ViewOptions) = project(asked, options).run().hiddenCallers?.text
        assertEquals("Called by 1 method in test files, hidden in View", callers(ViewOptions(tests = false)))
        assertEquals("Called by 2 unchanged methods, hidden in View", callers(ViewOptions(unchangedMethods = false)))
        assertEquals("Called by 1 method in test files, hidden in View; 1 unchanged method, hidden in View", callers(ViewOptions(tests = false, unchangedMethods = false)))
        val since = project(asked, ViewOptions(since = setOf("Pay#pay()"))).run()
        assertEquals("Called by 2 methods left out by Since My Last Review", since.hiddenCallers!!.text)
        assertEquals("Calls 1 field and 1 property, hidden in View; 1 constructor and 1 method left out by Since My Last Review", since.hiddenCallees!!.text)
        val inFlow = project(asked.copy(flows = listOf(flow)), ViewOptions(flow = "w")).run()
        assertTrue("What is only outside the flow is added with the plus", inFlow.moreCallers && inFlow.hiddenCallers == null)
        assertEquals("Calls 1 field and 1 property, hidden in View; 1 constructor not in this flow", inFlow.hiddenCallees!!.text)
    }

    @Test
    fun `whatever hides a neighbour, showing it works and every count stays right`() {
        val views = listOf(
            ViewOptions(tests = false), ViewOptions(unchangedMethods = false), ViewOptions(since = setOf("Pay#pay()")), ViewOptions(tests = false, unchangedMethods = false),
            ViewOptions(flow = "w"), ViewOptions(flow = "w", onlyFlow = false, tests = false),
        )
        val withFlow = asked.copy(flows = listOf(flow))
        for (view in views) for (callers in listOf(true, false)) {
            val around = Around("Api#run()", callers)
            val before = project(withFlow, view)
            val hidden = before.hidden[around]?.toSet() ?: continue
            val after = project(withFlow, if (view.flow != null && view.onlyFlow) view.copy(flowRevealed = mapOf(around to hidden)) else view.copy(revealed = mapOf(around to hidden)))
            assertEquals("$view", hidden, after.ids() - before.ids())
            assertEquals("$view", emptySet<String>(), before.ids() - after.ids())
            assertNull("$view", after.hidden[around])
            assertTrue("$view", (if (callers) after.run().hiddenCallers else after.run().hiddenCallees)!!.shown)
            assertTrue(after.summary, "${after.picture.members.count { ')' in it.id && "Order()" !in it.id }} methods shown" in after.summary)
        }
        val run = Around("Api#run()", callers = true)
        val off = project(asked, ViewOptions(tests = false))
        assertTrue(off.summary, "1 test file off" in off.summary)
        assertFalse("test" in project(asked, ViewOptions(tests = false, revealed = mapOf(run to setOf("ApiTest#runs()")))).summary)
        val two = asked.copy(members = asked.members + member("ApiTest#other()", METHOD))
        val one = project(two, ViewOptions(tests = false, revealed = mapOf(run to setOf("ApiTest#runs()"))))
        assertFalse("ApiTest#other()" in one.ids())
        assertTrue(one.summary, "1 other member of test files off" in one.summary)
    }

    @Test
    fun `the plus stays while there may be more to find, and leaving a flow hides what was shown in it`() {
        val run = project(model, ViewOptions()).run()
        assertTrue(run.moreCallees && run.hiddenCallees != null)
        val around = Around("Api#run()", callers = false)
        assertEquals(emptyMap<Around, Set<String>>(), ViewOptions(flow = "w", flowRevealed = mapOf(around to setOf("Order#total"))).withFlow(null).flowRevealed)
    }

    /** `Hub.run()` changed and calls [n] unchanged methods of `Util`. The constructor of `Hub` changed too, and calls 2 methods of `Setup`. */
    private fun hub(n: Int, start: String? = null, more: List<MapMember> = emptyList(), edges: List<MapEdge> = emptyList()) = MapModel(
        files = listOf("Hub", "Util", "Setup").map { file("h/$it.java", "shop.hub").copy(status = if (it == "Hub") Status.CHANGED else Status.EXISTING) },
        classes = listOf("Hub", "Util", "Setup").map { MapClass(it, "h/$it.java", null, it, ClassKind.CLASS) },
        members = listOf(member("Hub#run()", METHOD, Status.CHANGED), member("Hub#Hub()", CONSTRUCTOR, Status.CHANGED)) + (1..n).map { member("Util#u$it()", METHOD) } +
            (1..2).map { member("Setup#s$it()", METHOD) } + more,
        edges = (1..n).map { edge("Hub#run()", "Util#u$it()") } + (1..2).map { edge("Hub#Hub()", "Setup#s$it()") } + edges, start = start,
    )
    private val utilRow = unchangedRow("Util")
    private fun Projection.of(cls: String) = picture.members.filter { it.classId == cls }.map { it.id }

    @Test
    fun `more than three unchanged methods of a class share a row, and it opens`() {
        assertEquals("Three stay as they are", listOf("Util#u1()", "Util#u2()", "Util#u3()"), draw(model = hub(3)).of("Util"))
        val folded = draw(model = hub(4, edges = listOf(edge("Util#u1()", "Util#u2()"), edge("Util#u3()", "Util#u3()"))))
        assertEquals(listOf(utilRow), folded.of("Util"))
        val row = folded.picture.members.single { it.id == utilRow }
        assertEquals("4 unchanged methods" to true, row.label to row.folded)
        assertEquals(Status.EXISTING, row.status)
        assertEquals(listOf("4 unchanged methods", "1 call between them, not drawn", "u1()", "u2()", "u3()", "u4()"), row.tooltip.lines())
        assertTrue("Nothing is drawn from the row to itself", folded.picture.edges.none { it.from == utilRow })
        assertTrue(folded.summary, folded.summary.startsWith("1 method shown · 4 unchanged methods folded · "))

        val open = draw(ViewOptions(unfolded = setOf(utilRow)), model = hub(4))
        assertEquals(listOf(utilRow, "Util#u1()", "Util#u2()", "Util#u3()", "Util#u4()"), open.of("Util"))
        assertFalse(open.summary, "folded" in open.summary)
        assertEquals("Opening it moves no file", folded.picture.links, open.picture.links)
        val collapsed = draw(ViewOptions(collapsed = setOf("h/Util.java")), model = hub(4))
        assertEquals(listOf("4 methods"), collapsed.picture.files.single { it.id == "h/Util.java" }.notes)
        assertFalse(collapsed.summary, "folded" in collapsed.summary)
        assertTrue("4 methods in collapsed boxes" in collapsed.summary)
    }

    @Test
    fun `the row comes after the changes of its class, and its arrows are merged`() {
        val more = listOf(member("Util#own()", METHOD, Status.CHANGED)) + (1..2).map { member("Util#gone$it()", METHOD, Status.DELETED) }
        fun arrow(edges: List<MapEdge>) = draw(model = hub(4, more = more, edges = edges)).also { assertEquals(listOf("Util#own()", deletedRow("Util"), utilRow), it.of("Util")) }
            .picture.edges.single { it.from == "Hub#run()" && it.to == utilRow }
        assertEquals(4, arrow(emptyList()).count)
        assertEquals(Certainty.EXACT, arrow(emptyList()).certainty)
        val possible = hub(4).let { it.copy(edges = it.edges.map { e -> if (e.to.startsWith("Util")) e.copy(certainty = Certainty.POSSIBLE) else e }) }
        fun certainty(of: MapModel) = draw(model = of).picture.edges.single { it.to == utilRow }.certainty
        assertEquals("Dashed only when every call is possible", Certainty.POSSIBLE, certainty(possible))
        assertEquals(Certainty.EXACT, certainty(possible.copy(edges = possible.edges + edge("Hub#run()", "Util#u1()"))))
    }

    @Test
    fun `what matters is never folded, and maps from the caret fold nothing`() {
        fun left(model: MapModel, options: ViewOptions = ViewOptions()) = draw(options, model = model).of("Util") - utilRow
        val changed = listOf(member("Setup#new()", METHOD, Status.NEW))
        assertEquals("It links two changes", listOf("Util#u1()"), left(hub(5, more = changed, edges = listOf(edge("Util#u1()", "Setup#new()")))))
        assertEquals("A hidden change is no link", emptyList<String>(), left(hub(5, edges = listOf(edge("Util#u1()", "Hub#Hub()")))))
        val hard = hub(5).let { it.copy(members = it.members.map { m -> if (m.id == "Util#u2()") m.copy(attention = Attention(AttentionLevel.LOOK_HARD, listOf("Writes to database"))) else m }) }
        assertEquals(listOf("Util#u2()"), left(hard))
        assertEquals(listOf("Util#u3()"), left(hub(5), ViewOptions(asked = setOf("Util#u3()"))))
        assertEquals(listOf("Util#u3()"), left(hub(5), ViewOptions(revealed = mapOf(Around("Hub#run()", callers = false) to setOf("Util#u3()")))))
        val withFlow = hub(6).copy(flows = listOf(MapFlow("w", "GET /run", listOf("Hub#run()", "Util#u4()"))))
        assertEquals(listOf("Util#u4()"), left(withFlow, ViewOptions(flow = "w", onlyFlow = false)))
        val rest = draw(ViewOptions(asked = setOf("Util#u1()", "Util#u2()")), model = hub(5))
        assertEquals("Three that are left need no row", 5, rest.of("Util").size)
        val caret = draw(model = hub(5, start = "Hub#run()"))
        assertEquals(5, caret.of("Util").size)
        assertEquals(listOf("Setup#s1()", "Setup#s2()"), caret.of("Setup"))
    }

    @Test
    fun `methods that only a hidden change brings in are left out, and its class says so`() {
        val hidden = draw(model = hub(1))
        assertEquals(emptyList<String>(), hidden.of("Setup"))
        assertFalse(hidden.picture.files.any { it.name == "Setup.java" })
        assertEquals(listOf("1 changed constructor hidden, calls 2 methods"), hidden.picture.classes.single { it.id == "Hub" }.notes)
        assertTrue(hidden.summary, "2 unchanged methods linked only to hidden changes off" in hidden.summary)
        assertEquals(setOf("Setup#s1()", "Setup#s2()"), hidden.leftOut)

        for (options in listOf(ViewOptions(Toggles(constructors = true)), ViewOptions(classToggles = mapOf("Hub" to Toggles(constructors = true))))) {
            val shown = draw(options, model = hub(1))
            assertEquals(listOf("Setup#s1()", "Setup#s2()"), shown.of("Setup"))
            assertFalse(shown.summary, "hidden changes" in shown.summary)
        }
        val both = draw(model = hub(1, edges = listOf(edge("Hub#run()", "Setup#s1()"))))
        assertEquals("A shown change calls it too", listOf("Setup#s1()"), both.of("Setup"))
        assertEquals(listOf("1 changed constructor hidden, calls 1 method"), both.picture.classes.single { it.id == "Hub" }.notes)

        val further = hub(1, more = listOf(member("Setup#impl()", METHOD), member("Hub#limit", FIELD, Status.CHANGED), member("Setup#reads()", METHOD)),
            edges = listOf(edge("Setup#s1()", "Setup#impl()"), edge("Setup#reads()", "Hub#limit")))
        val drawn = draw(model = further)
        assertEquals("Also what is only reached through them", emptyList<String>(), drawn.of("Setup"))
        assertEquals(listOf("1 changed constructor hidden, calls 2 methods", "1 changed field hidden, used by 1 method"), drawn.picture.classes.single { it.id == "Hub" }.notes)
        assertTrue(drawn.summary, "4 unchanged methods linked only to hidden changes off" in drawn.summary)
        assertEquals("One can be asked for", listOf("Setup#s2()"), draw(ViewOptions(asked = setOf("Setup#s2()")), model = hub(1)).of("Setup"))
    }

    @Test
    fun `without unchanged methods the changes and what links them stay`() {
        val linked = hub(5, more = listOf(member("Setup#new()", METHOD, Status.NEW)), edges = listOf(edge("Util#u1()", "Setup#new()")))
        val off = draw(ViewOptions(unchangedMethods = false), model = linked)
        assertEquals(setOf("Hub#run()", "Util#u1()", "Setup#new()"), off.ids())
        assertTrue(off.summary, "4 unchanged methods off" in off.summary)
        assertTrue("Each is counted once", "2 unchanged methods linked only to hidden changes off" in off.summary)
        assertEquals("What was asked for stays", setOf("Hub#run()", "Util#u2()"), draw(ViewOptions(unchangedMethods = false, asked = setOf("Util#u2()")), model = hub(5)).ids())
        assertEquals("A step of the flow stays", true, "Util#u4()" in draw(ViewOptions(unchangedMethods = false, flow = "w", onlyFlow = false),
            model = hub(5).copy(flows = listOf(MapFlow("w", "GET /run", listOf("Hub#run()", "Util#u4()"))))).ids())
        val caret = draw(ViewOptions(unchangedMethods = false), model = hub(5, start = "Hub#run()"))
        assertEquals("From the caret it still only covers callers", 5, caret.of("Util").size)
    }

    @Test
    fun `every unchanged method is drawn, folded or counted as off`() {
        val model = hub(6, more = listOf(member("Setup#new()", METHOD, Status.NEW)), edges = listOf(edge("Util#u1()", "Setup#new()")))
        val all = model.members.count { it.status == Status.EXISTING }
        fun number(summary: String, what: String) = Regex("(\\d+) unchanged methods? $what").find(summary)?.groupValues?.get(1)?.toInt() ?: 0
        for (options in listOf(ViewOptions(), ViewOptions(unchangedMethods = false), ViewOptions(unfolded = setOf(utilRow)), ViewOptions(asked = setOf("Util#u2()", "Setup#s1()")), ViewOptions(Toggles(constructors = true)))) {
            val drawn = draw(options, model = model)
            val shown = drawn.picture.members.count { it.status == Status.EXISTING && it.folded == null }
            assertEquals(drawn.summary, all, shown + number(drawn.summary, "folded") + number(drawn.summary, "linked only") + number(drawn.summary, "off"))
        }
    }

    @Test
    fun `a tick only shows on what can be reviewed`() {
        val picture = project(model, ViewOptions(), reviewed = { id -> (id == "Pay#pay()").takeIf { id != "Order#close()" && id != "Order" } }).picture
        assertEquals(true, picture.members.single { it.id == "Pay#pay()" }.reviewed)
        assertEquals(false, picture.members.single { it.id == "Api#run()" }.reviewed)
        assertEquals(null, picture.members.single { it.id == "Order#close()" }.reviewed)
        assertEquals(null, picture.classes.single { it.id == "Order" }.reviewed)
    }

    private val flow = MapFlow("w", "GET /run", listOf("Api#run()", "Pay#pay()", "Order#close()"), mapOf("Order#close()" to "loop"))

    @Test fun `a chosen flow numbers its steps and says what is not part of it`() {
        val drawn = draw(ViewOptions(flow = "w"), model = model.copy(flows = listOf(flow)))
        val steps = drawn.picture.members.associate { m -> m.id to m.tags.firstOrNull { it.kind == "step" }?.text }.filterValues { it != null }
        assertEquals(mapOf("Api#run()" to "1", "Pay#pay()" to "2", "Order#close()" to "3 · loop"), steps)
        val lit = drawn.picture.flow!!
        assertFalse("Api#list()" in lit.boxes)
        assertTrue(lit.boxes.containsAll(listOf("Api#run()", "Api", "a/Api.java", "Pay")))
        assertEquals(setOf("Api#run() -> Order#close()", "Api#run() -> Pay#pay()"), lit.edges.toSet())
    }

    @Test fun `a collapsed box says which steps it holds`() {
        val drawn = draw(ViewOptions(flow = "w", onlyFlow = false, collapsed = setOf("a/Order.java")), model = model.copy(flows = listOf(flow)))
        assertTrue(drawn.picture.files.single { it.id == "a/Order.java" }.notes.first().endsWith("step 3"))
        assertTrue("Api#run() -> a/Order.java" in drawn.picture.flow!!.edges)
    }

    @Test fun `a changed file whose changes are not on the map says so only when nothing in it changed`() {
        fun notes(start: String?) = draw(model = MapModel(
            files = listOf(file("a/A.java", "a").copy(status = Status.CHANGED)), classes = listOf(MapClass("A", "a/A.java", name = "A", kind = ClassKind.CLASS)),
            members = listOf(member("A#f()", METHOD)), edges = emptyList(), start = start,
        )).picture.files.single().notes
        assertEquals(listOf("No class or member changed"), notes(null))
        assertEquals("From the caret, changed methods may simply not be on the map", emptyList<String>(), notes("A#f()"))
    }

    @Test fun `no flow is drawn until one is chosen`() {
        assertEquals(null, draw(model = model.copy(flows = listOf(flow))).picture.flow)
    }

    @Test fun `an explanation is labelled and changes nothing that is drawn`() {
        val plain = project(model, ViewOptions())
        val called = model.copy(edges = model.edges.map { if (it.to == "Order#close()") it.copy(callSites = emptyList()) else it })
        val asked = mutableListOf<String>()
        val shown = project(called, ViewOptions()) { what ->
            asked += what.id
            Found(Explanation("h", "Fake", "Runs it.", "May fail."), outOfDate = what.id == "Pay#pay()").takeIf { what.id in setOf("Api#run()", "Pay#pay()", "Api#run() -> Pay#pay()") }
        }
        val run = shown.picture.members.single { it.id == "Api#run()" }
        assertEquals(PictureExplanation("AI explanation", "Runs it.", "May fail.", "Fake"), run.explanation)
        assertEquals("AI explanation (Fake): Runs it.\nAI warning: May fail.", run.explanation!!.sentence())
        assertEquals(listOf("Api#run() -> Pay#pay()"), shown.picture.edges.filter { it.explanation != null }.map { it.id })
        assertFalse("Only calls with a line in the code", "Api#run() -> Order#close()" in asked)
        assertFalse("Only calls between methods", asked.any { "Order#total" in it })
        assertEquals("AI explanation · Out of date", shown.picture.members.single { it.id == "Pay#pay()" }.explanation!!.title)
        assertEquals("In: nothing · Out: nothing", run.inOut)
        fun Projection.without() = picture.copy(
            members = picture.members.map { it.copy(explanation = null) }, edges = picture.edges.map { it.copy(explanation = null, count = 1, tooltip = "") },
        )
        assertEquals(plain.without(), shown.without())
    }

    @Test fun `grouping by layer uses the annotation and puts the rest in Other`() {
        val layered = model.copy(files = model.files.map { it.copy(layer = "Controller".takeIf { _ -> it.path == "a/Api.java" }) })
        assertEquals(listOf("Controller", "Other", "Tests"), draw(by = GroupBy.LAYER, model = layered).picture.groups.map { it.name })
    }

    private fun draw(options: ViewOptions = ViewOptions(), by: GroupBy = GroupBy.PACKAGE, model: MapModel = this.model): Projection =
        project(Grouping.of(model, by).apply(model), options)

    private fun Projection.arrows() = picture.edges.map { "${it.from} -> ${it.to}" }

    @Test fun `members that are off do not appear and their arrows follow the plan`() {
        val drawn = draw()
        assertEquals(listOf("Api#run()", "Api#list()", "Order#close()", "Pay#pay()", "ApiTest#runs()"), drawn.picture.members.map { it.id })
        assertTrue("an object creation points to the class header", "Api#run() -> Order" in drawn.arrows())
        assertFalse(drawn.arrows().any { "total" in it })
    }

    @Test fun `each toggle brings back its own members and arrows`() {
        assertTrue("Api#run() -> Order#Order()" in draw(ViewOptions(Toggles(constructors = true))).arrows())
        assertEquals("a read and a write are one arrow", 1, draw(ViewOptions(Toggles(fields = true))).arrows().count { it == "Api#run() -> Order#total" })
        assertTrue("Api#run() -> Order#property:total" in draw(ViewOptions(Toggles(accessors = true))).arrows())
    }

    @Test fun `a class can override the toggles`() {
        val drawn = draw(ViewOptions(classToggles = mapOf("Order" to Toggles(fields = true))))
        assertTrue(drawn.picture.members.any { it.id == "Order#total" })
    }

    @Test fun `hidden changed members are counted on the class`() {
        val notes = draw().picture.classes.single { it.id == "Order" }.notes
        assertEquals(listOf("1 changed constructor hidden", "2 changed fields hidden"), notes)
    }

    @Test fun `everything hidden or unresolved is counted`() {
        val summary = draw(ViewOptions(unchangedMethods = false, tests = false)).summary
        for (part in listOf("1 constructor, 2 fields, 1 property off", "2 unchanged methods off", "1 test file off", "1 unresolved call", "2 changed files that are not Java")) {
            assertTrue("$part in $summary", part in summary)
        }
        assertEquals("1 unresolved", draw().picture.members.first().tags.single { it.action == "unresolved" }.text)
    }

    @Test fun `packages are grouped after the part all files share`() {
        val drawn = draw().picture
        assertEquals(listOf("order", "payment", "Tests"), drawn.groups.map { it.name })
        assertEquals("web", drawn.files.first { it.name == "Api.java" }.label)
        assertEquals("tests keep their package as a label", "order.web", drawn.files.first { it.name == "ApiTest.java" }.label)
    }

    @Test fun `modules and none`() {
        assertEquals(listOf("app", "pay", "Tests"), draw(by = GroupBy.MODULE).picture.groups.map { it.name })
        val withoutTests = draw(ViewOptions(tests = false), GroupBy.NONE).picture
        assertEquals(emptyList<String>(), withoutTests.groups.map { it.name })
    }

    @Test fun `one group is not drawn`() {
        val single = model.copy(files = model.files.map { it.copy(packageName = "shop.order", test = false) })
        assertEquals(0, draw(model = single).picture.groups.size)
    }

    @Test fun `adding a file does not regroup the others`() {
        val grouping = Grouping.of(model, GroupBy.PACKAGE)
        val before = grouping.apply(model)
        val more = model.copy(files = model.files + file("x/Mail.java", "library.mail"))
        val after = grouping.apply(more, before.groups)
        assertEquals(before.files.map { it.groupId }, after.files.dropLast(1).map { it.groupId })
        assertEquals("known groups keep their order", before.groups, after.groups.filter { it in before.groups })
    }

    @Test fun `a collapsed group keeps its arrows and says what it holds`() {
        val payment = draw().picture.groups.single { it.name == "payment" }.id
        val drawn = draw(ViewOptions(collapsed = setOf(payment)))
        assertEquals("1 changed method", drawn.picture.groups.single { it.id == payment }.summary)
        assertTrue("Api#run() -> $payment" in drawn.arrows())
        assertFalse(drawn.picture.files.any { it.name == "Pay.java" })
    }

    @Test fun `a collapsed file says how many methods it hides`() {
        val drawn = draw(ViewOptions(collapsed = setOf("a/Api.java")))
        assertEquals(listOf("2 methods, 1 changed"), drawn.picture.files.first().notes)
        assertTrue("a/Api.java -> Pay#pay()" in drawn.arrows())
        assertTrue("2 methods in collapsed boxes" in drawn.summary)
    }

    @Test fun `tests start collapsed, and so do the least important files above 40 methods`() {
        assertEquals(setOf(TESTS_GROUP), initiallyCollapsed(model))
        val extra = (1..50).map { member("Pay#m$it()", METHOD, Status.CHANGED) }
        val large = model.copy(members = model.members + extra + (1..60).map { member("Order#n$it()", METHOD, Status.CHANGED) })
        assertEquals(setOf(TESTS_GROUP, "a/Api.java", "b/Pay.java"), initiallyCollapsed(large))
        val unchanged = model.copy(members = model.members + (1..50).map { member("Pay#m$it()", METHOD) } + (1..30).map { member("Order#n$it()", METHOD, Status.CHANGED) })
        assertEquals("Unchanged methods share a row, so they take the room of one", setOf(TESTS_GROUP), initiallyCollapsed(unchanged))
    }

    @Test fun `a refresh keeps what is open, but does not open a flood of new files`() {
        val added = MapFile("n/New.java", path = "n/New.java", status = Status.NEW)
        val methods = (1..50).map { member("New#m$it()", METHOD).copy(attention = Attention(AttentionLevel.LOOK_HARD, listOf("Writes to database"))) }
        val now = model.copy(files = model.files + added, classes = model.classes + MapClass("New", added.id, null, "New", ClassKind.CLASS), members = model.members + methods)
        assertEquals(setOf("a/Api.java", added.id), collapsedAfterRefresh(setOf("a/Api.java"), model, now))
        assertEquals("Files opened by hand stay open.", emptySet<String>(), collapsedAfterRefresh(emptySet(), now, now))
    }

    @Test fun `many callers become one box`() {
        val busy = model.copy(members = model.members.map { if (it.id == "Pay#pay()") it.copy(callerCount = 37) else it })
        val box = draw(model = busy).picture.files.single { it.callersOf != null }
        assertEquals("37 callers", box.name)
        assertTrue("${box.id} -> Pay#pay()" in draw(model = busy).arrows())
    }

    private fun flowView(options: ViewOptions = ViewOptions(), flow: MapFlow = this.flow) = draw(options.copy(flow = "w"), model = model.copy(flows = listOf(flow)))

    @Test fun `a chosen flow is shown on its own, and what that leaves out is counted`() {
        val drawn = flowView()
        assertEquals(flow.steps.toSet(), drawn.picture.members.map { it.id }.toSet())
        assertEquals(setOf("Api.java", "Order.java", "Pay.java"), drawn.picture.files.map { it.name }.toSet())
        assertEquals(setOf("Api#run() -> Order#close()", "Api#run() -> Pay#pay()"), drawn.arrows().toSet())
        assertTrue("Only what is shown decides the columns", drawn.picture.links.none { it.from == "t/ApiTest.java" })
        assertTrue(drawn.picture.flow!!.only)
        assertEquals("Showing GET /run · no changed method is left out", drawn.flowNote)
        // Order(), total and id are changed. list(), property:total and runs() are not.
        assertTrue(drawn.summary, "3 other changes, 3 unchanged members not in this flow" in drawn.summary)

        val short = flowView(flow = flow.copy(steps = listOf("Api#run()", "Order#close()"), notFollowed = 2))
        assertEquals("Showing GET /run · 1 changed method not in this flow · 2 calls not followed", short.flowNote)
        assertFalse(short.picture.files.any { it.name == "Pay.java" })
        assertEquals("The whole map says nothing about it", null, draw().flowNote)
    }

    @Test fun `a flow has collapsed boxes and added methods of its own`() {
        val options = ViewOptions(collapsed = setOf("a/Order.java"), flowAdded = setOf("Api#list()"), flowCollapsed = setOf("b/Pay.java"))
        val inside = flowView(options).picture
        assertEquals(setOf("Api#run()", "Api#list()", "Order#close()"), inside.members.map { it.id }.toSet())
        assertEquals("What was added has no number", emptyList<String>(), inside.members.single { it.id == "Api#list()" }.tags.filter { it.kind == "step" }.map { it.text })
        assertEquals(listOf("b/Pay.java"), inside.files.filter { it.collapsed }.map { it.id })
        assertEquals("Leaving it brings back the same map", draw(ViewOptions(collapsed = setOf("a/Order.java"))).picture, draw(options.withFlow(null)).picture)
    }

    @Test fun `known callers outside a flow can be added`() {
        fun run(options: ViewOptions) = flowView(options).picture.members.single { it.id == "Api#run()" }
        val shown = model.copy(members = model.members.map { it.copy(callersShown = true, calleesShown = true) }, flows = listOf(flow))
        fun more(options: ViewOptions) = draw(options, model = shown).picture.members.single { it.id == "Api#run()" }.moreCallers
        assertTrue(run(ViewOptions()).moreCallers)
        assertFalse(more(ViewOptions()))
        assertTrue(more(ViewOptions(flow = "w")))
        assertFalse(more(ViewOptions(flow = "w", flowAdded = setOf("Api#list()", "ApiTest#runs()"))))
        assertFalse("Fields are off, so adding them would show nothing", draw(ViewOptions(flow = "w"), model = shown).picture.members.single { it.id == "Api#run()" }.moreCallees)
    }

    @Test fun `what only came onto the map for a flow is not on the whole map`() {
        val drawn = draw(ViewOptions(absent = setOf("Order#close()")))
        assertFalse(drawn.picture.members.any { it.id == "Order#close()" })
        assertTrue("Order#close()" in flowView(ViewOptions(absent = setOf("Order#close()"), onlyFlow = false)).picture.members.map { it.id })
    }

    /** Files that each call the next few, all in one package or in packages of ten. */
    private fun many(files: Int, calls: Int, packageOf: (Int) -> String = { "shop.big.part${it / 10}" }): MapModel {
        fun id(i: Int) = "C$i#run()"
        return MapModel(
            files = (0 until files).map { file("c/C$it.java", packageOf(it)) },
            classes = (0 until files).map { MapClass("C$it", "c/C$it.java", null, "C$it", ClassKind.CLASS) },
            members = (0 until files).map { member(id(it), METHOD, Status.CHANGED) },
            edges = (0 until files).flatMap { i -> (1..calls).filter { i + it < files }.map { edge(id(i), id(i + it)) } },
        )
    }

    @Test fun `too many arrows are counted, never dropped, and arrows of a flow are drawn`() {
        val few = many(40, 1)
        assertFalse(draw(model = few).picture.edges.any { it.counted })
        assertEquals(setOf(TESTS_GROUP), initiallyCollapsed(few))

        val lots = many(30, 5)
        val drawn = draw(model = lots)
        assertTrue(lots.edges.size > MAX_ARROWS)
        assertEquals(lots.edges.size, drawn.picture.edges.count { it.counted })
        assertTrue(drawn.summary, "${lots.edges.size} arrows shown as counts" in drawn.summary)
        assertEquals("It opens as an overview", lots.files.map { it.id }.toSet() + TESTS_GROUP, initiallyCollapsed(lots))

        val flow = MapFlow("w", "GET /run", listOf("C0#run()", "C1#run()"))
        val lit = draw(ViewOptions(flow = "w", onlyFlow = false), model = lots.copy(flows = listOf(flow))).picture
        assertEquals(listOf("C0#run() -> C1#run()"), lit.edges.filter { !it.counted }.map { it.id })
        assertEquals(listOf(false), draw(ViewOptions(flow = "w"), model = lots.copy(flows = listOf(flow))).picture.edges.map { it.counted })
    }

    private fun Projection.sums() = picture.between.associate { (it.from.substringAfter("part") to it.to.substringAfter("part")) to it.count }

    @Test fun `one arrow each way between groups adds up the counted arrows`() {
        // Files 0 to 29 in three packages of ten. Each calls the next five, and the last one calls the first.
        val lots = many(30, 5).let { it.copy(edges = it.edges + edge("C29#run()", "C0#run()")) }
        val drawn = draw(model = lots)
        assertEquals(mapOf(("0" to "1") to 15, ("1" to "2") to 15, ("2" to "0") to 1), drawn.sums())
        for (arrow in drawn.picture.between) {
            assertEquals("Each call is behind it once", arrow.count, drawn.betweenGroups.getValue(arrow.id).toSet().size)
            assertTrue(drawn.picture.edges.map { it.id }.containsAll(arrow.behind))
        }
        val text = drawn.picture.between.single { it.count == 1 }.tooltip
        assertTrue(text, " calls " in text && "\n1 call\n" in text)

        val overview = draw(ViewOptions(collapsed = initiallyCollapsed(lots)), model = lots)
        assertEquals("Collapsing files changes no total", drawn.sums(), overview.sums())
        val groups = drawn.picture.groups.map { it.id }
        assertEquals("Nor does collapsing one group", drawn.sums(), draw(ViewOptions(collapsed = setOf(groups.last())), model = lots).sums())
    }

    @Test fun `an arrow between groups is dashed only when every call is possible`() {
        fun certainties(sure: Int) = many(30, 5).let { map ->
            draw(model = map.copy(edges = map.edges.mapIndexed { i, e -> e.copy(certainty = if (i < sure) Certainty.EXACT else Certainty.POSSIBLE) })).picture.between.map { it.certainty }
        }
        assertEquals(listOf(Certainty.POSSIBLE, Certainty.POSSIBLE), certainties(0))
        assertEquals("The calls of file 9 come after 45 others", listOf(Certainty.EXACT, Certainty.POSSIBLE), certainties(50))
    }

    @Test fun `there are no arrows between groups on small maps, without groups, or in a flow`() {
        assertEquals(emptyList<PictureEdge>(), draw(model = many(40, 1)).picture.between)
        assertEquals(emptyList<PictureEdge>(), draw(model = many(30, 5) { "shop.big" }).picture.between)
        val flow = MapFlow("w", "GET /run", listOf("C9#run()", "C10#run()"))
        val lots = many(30, 5).copy(flows = listOf(flow))
        assertEquals(emptyList<PictureEdge>(), draw(ViewOptions(flow = "w"), model = lots).picture.between)
        assertEquals("The call that the flow draws is not counted again", 14, draw(ViewOptions(flow = "w", onlyFlow = false), model = lots).sums()["0" to "1"])
    }

    @Test fun `every arrow of a large map can be asked for`() {
        val lots = many(30, 5)
        val counted = draw(model = lots)
        val all = draw(ViewOptions(allArrows = true), model = lots)
        assertEquals(lots.edges.size, counted.tooMany)
        assertEquals("So the way back can still be offered", lots.edges.size, all.tooMany)
        assertFalse(all.picture.edges.any { it.counted })
        assertEquals(emptyList<PictureEdge>(), all.picture.between)
        assertFalse(all.summary, "shown as counts" in all.summary)
        assertEquals("A small map offers neither", 0, draw(model = many(40, 1)).tooMany)
    }

    @Test fun `the caret's own file stays open in an overview`() {
        val lots = many(30, 5).copy(start = "C3#run()")
        assertFalse("c/C3.java" in initiallyCollapsed(lots))
        assertTrue("c/C4.java" in initiallyCollapsed(lots))
    }

    @Test fun `a group that holds nearly every file is split by the next part of the name`() {
        fun names(files: Int, packageOf: (Int) -> String) = draw(model = many(files, 1, packageOf)).picture.groups.map { it.name }
        val crowded = { i: Int -> if (i < 3) "shop.mail" else "shop.order.part${i % 3}" }
        assertEquals(listOf("mail", "order.part0", "order.part1", "order.part2"), names(30, crowded).sorted())
        assertEquals("A small map keeps its groups", listOf("mail", "order"), names(12, crowded).sorted())
        assertEquals("Not into a box for every file", listOf("mail", "order"), names(30) { i -> if (i < 3) "shop.mail" else "shop.order.p$i" }.sorted())
        assertEquals("Folders too", listOf("mail", "order/part0", "order/part1"), names(30) { i -> if (i < 3) "/shop/mail" else "/shop/order/part${i % 2}" }.sorted())
        val labels = draw(model = many(30, 1) { i -> if (i < 3) "shop.mail" else "shop.order.part${i % 2}.data" }).picture.files.mapNotNull { it.label }.distinct()
        assertEquals("The label is what the group does not say", listOf("data"), labels)
    }

    @Test fun `a file with only its own class is one box, whatever is switched off or opened`() {
        val whole = model.copy(files = model.files.map { if (it.path == "b/Pay.java") it.copy(onlyClass = "Pay", alsoUnstaged = true) else it },
            classes = model.classes.map { if (it.id == "Pay") it.copy(kind = ClassKind.RECORD) else it })
        fun one(options: ViewOptions = ViewOptions(), of: MapModel = whole) = draw(options, model = of).picture.files.single { it.id == "b/Pay.java" }
        assertEquals("Pay", one().only)
        assertEquals("What only the class said is in the one name", "record Pay.java", one().name)
        assertEquals("What the file said stays", listOf("Also has unstaged edits"), one().notes)
        assertNull("The others are as they were", draw(model = whole).picture.files.first { it.id != "b/Pay.java" }.only)
        val drawn = draw(model = whole).picture
        assertEquals("Only the drawing differs", draw(model = model).picture.let { it.members to it.edges }, drawn.members to drawn.edges)
        for (all in listOf(true, false)) assertEquals("Pay", one(ViewOptions(toggles = Toggles(constructors = all, fields = all, accessors = all))).only)
        assertNull("Collapsed, it is only the file", one(ViewOptions(collapsed = setOf("b/Pay.java"))).only)
        assertEquals("Pay.java", one(ViewOptions(collapsed = setOf("b/Pay.java"))).name)
        // It came from another version of the file.
        val second = whole.copy(classes = whole.classes + MapClass("Other", "b/Pay.java", null, "Other", ClassKind.CLASS, Status.CHANGED))
        assertNull(one(of = second).only)
    }

    @Test fun `a file says which of its classes are not shown`() {
        fun file(names: Map<String, String>, options: ViewOptions = ViewOptions()) =
            draw(options, model = model.copy(files = model.files.map { if (it.path == "b/Pay.java") it.copy(classNames = names) else it })).picture.files.single { it.id == "b/Pay.java" }
        val all = mapOf("Pay" to "Pay", "Fee" to "Fee", "Pay.Line" to "Pay.Line")
        assertEquals("2 more classes", file(all).more)
        assertTrue(file(all).tooltip, file(all).tooltip.endsWith("\n2 more classes in this file, not shown: Fee, Pay.Line"))
        assertEquals("1 more class", file(all - "Fee").more)
        assertNull("Every class is shown", file(mapOf("Pay" to "Pay")).more)
        assertNull("Not known", file(emptyMap()).more)
        assertNull("Collapsed, it shows no class at all", file(all, ViewOptions(collapsed = setOf("b/Pay.java"))).more)
        val many = file((1..30).associate { "C$it" to "C$it" } + ("Pay" to "Pay"))
        assertEquals("30 more classes", many.more)
        assertTrue(many.tooltip, many.tooltip.endsWith("C20 and 10 more"))
    }

    @Test fun `recursion stays and an arrow remembers its calls`() {
        val drawn = draw(model = model.copy(edges = model.edges + edge("Pay#pay()", "Pay#pay()")))
        assertTrue("Pay#pay() -> Pay#pay()" in drawn.arrows())
        val creation = drawn.picture.edges.single { it.to == "Order" }
        assertEquals("Order#Order()", drawn.arrows.getValue(creation.id).single().to)
    }

    private fun file(path: String, pkg: String, module: String = "app", test: Boolean = false) =
        MapFile(path, path = path, status = Status.CHANGED, test = test, packageName = pkg, module = module)

    private fun cls(name: String) =
        MapClass(name, mapOf("Api" to "a/Api.java", "Order" to "a/Order.java", "Pay" to "b/Pay.java", "ApiTest" to "t/ApiTest.java").getValue(name), null, name, ClassKind.CLASS)

    private fun member(id: String, kind: MemberKind, status: Status = Status.EXISTING) =
        MapMember(id, id.substringBefore('#'), kind, id.substringAfter('#').removePrefix("property:"), status)

    private fun edge(from: String, to: String, kind: EdgeKind = EdgeKind.CALLS) =
        MapEdge(from, to, kind, Certainty.EXACT, 1, null, listOf(CallSite(3)))
}
