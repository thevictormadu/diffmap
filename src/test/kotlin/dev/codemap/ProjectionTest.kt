package dev.codemap

import dev.codemap.explain.Explanation
import dev.codemap.explain.Found
import dev.codemap.model.CallSite
import dev.codemap.model.Certainty
import dev.codemap.model.ClassKind
import dev.codemap.model.EdgeKind
import dev.codemap.model.MapClass
import dev.codemap.model.MapEdge
import dev.codemap.model.MapFile
import dev.codemap.model.MapFlow
import dev.codemap.model.MapMember
import dev.codemap.model.MapModel
import dev.codemap.model.MemberKind
import dev.codemap.model.MemberKind.CONSTRUCTOR
import dev.codemap.model.MemberKind.FIELD
import dev.codemap.model.MemberKind.METHOD
import dev.codemap.model.MemberKind.PROPERTY
import dev.codemap.model.Status
import dev.codemap.model.UnresolvedCall
import dev.codemap.view.GroupBy
import dev.codemap.view.Grouping
import dev.codemap.view.PictureExplanation
import dev.codemap.view.Projection
import dev.codemap.view.TESTS_GROUP
import dev.codemap.view.Toggles
import dev.codemap.view.ViewOptions
import dev.codemap.view.collapsedAfterRefresh
import dev.codemap.view.initiallyCollapsed
import dev.codemap.view.project
import org.junit.Assert.assertEquals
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

    @Test
    fun `since my last review shows those changes with one step around them, and counts the rest`() {
        val all = project(model, ViewOptions(tests = true, unchangedCallers = true))
        val since = project(model, ViewOptions(tests = true, unchangedCallers = true, since = setOf("Pay#pay()")))
        assertEquals(listOf("Api#run()", "Pay#pay()"), since.picture.members.map { it.id })
        assertEquals(listOf("Api#run() -> Pay#pay()"), since.picture.edges.map { it.id })
        assertEquals(listOf("a/Api.java", "b/Pay.java"), since.picture.files.map { it.name }.map { name -> model.files.single { it.name == name }.path })
        assertTrue(all.picture.members.size > 2)
        // Order(), total and id were changed. list(), property:total, close() and runs() were not.
        assertTrue(since.summary, "3 changes from before your last review off · 4 unchanged members off" in since.summary)
        val flowToo = project(model.copy(flows = listOf(flow)), ViewOptions(since = setOf("Pay#pay()"), flow = "w"))
        assertTrue("A chosen flow stays complete", flowToo.picture.members.map { it.id }.containsAll(flow.steps))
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
        val drawn = draw(ViewOptions(flow = "w", collapsed = setOf("a/Order.java")), model = model.copy(flows = listOf(flow)))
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
        val summary = draw(ViewOptions(unchangedCallers = false, tests = false)).summary
        for (part in listOf("1 constructor, 2 fields, 1 property off", "1 unchanged caller off", "1 test file off", "1 unresolved call", "2 changed files that are not Java")) {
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
        val extra = (1..50).map { member("Pay#m$it()", METHOD) }
        val large = model.copy(members = model.members + extra + (1..30).map { member("Order#n$it()", METHOD, Status.CHANGED) })
        assertEquals(setOf(TESTS_GROUP, "b/Pay.java"), initiallyCollapsed(large))
    }

    @Test fun `a refresh keeps what is open, but does not open a flood of new files`() {
        val added = MapFile("n/New.java", path = "n/New.java", status = Status.NEW)
        val methods = (1..50).map { member("New#m$it()", METHOD) }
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
