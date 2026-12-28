package dev.diffmap

import com.intellij.openapi.project.Project
import com.intellij.openapi.vfs.VirtualFile
import com.intellij.testFramework.PlatformTestUtil
import com.intellij.testFramework.fixtures.JavaCodeInsightFixtureTestCase
import dev.diffmap.analysis.CaretStart
import dev.diffmap.analysis.Location
import dev.diffmap.analysis.MapBuilder
import dev.diffmap.analysis.REMOTE_LANGUAGES
import dev.diffmap.analysis.RemoteBox
import dev.diffmap.analysis.RemoteCall
import dev.diffmap.analysis.RemoteCallers
import dev.diffmap.analysis.RemoteCalls
import dev.diffmap.analysis.RemoteClass
import dev.diffmap.analysis.RemoteFile
import dev.diffmap.analysis.RemoteImplementations
import dev.diffmap.analysis.RemoteLanguage
import dev.diffmap.analysis.RemoteMember
import dev.diffmap.analysis.RemoteVersion
import dev.diffmap.analysis.canMap
import dev.diffmap.analysis.hashOf
import dev.diffmap.analysis.languageNames
import dev.diffmap.changes.ChangeSet
import dev.diffmap.changes.ChangesException
import dev.diffmap.changes.FileChange
import dev.diffmap.changes.Version
import dev.diffmap.model.CallSite
import dev.diffmap.model.Certainty
import dev.diffmap.model.ClassKind
import dev.diffmap.model.EdgeKind
import dev.diffmap.model.MapModel
import dev.diffmap.model.MemberKind
import dev.diffmap.model.Status
import dev.diffmap.model.UnresolvedCall
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.future.asCompletableFuture

/**
 * A made-up program that reads a made-up language, so the way in for finished data can be tested without Rider. A line is a
 * method: `Till.pay [POST /pay] = Till.fee Port.send? lib:Log`. A `?` marks a possible call, `lib:` one of a library, and
 * `Mail.send : Port.send = ` implements another method.
 */
internal class Program(private val root: () -> VirtualFile) : RemoteLanguage {
    val trips = mutableListOf<String>()
    var broken: String? = null
    /** While set, nothing is said about calls until it is completed. */
    @Volatile var gate: CompletableDeferred<Unit>? = null

    override val name get() = "Lines"
    override fun handles(path: String) = path.endsWith(".lines")

    private class Line(val cls: String, val name: String, val entry: String?, val implements: String?, val body: List<String>, val text: String, val offset: Int)

    private fun linesOf(text: String): List<Line> {
        var offset = 0
        return text.lines().mapNotNull { line ->
            val start = offset
            offset += line.length + 1
            val (head, body) = line.split('=', limit = 2).takeIf { it.size == 2 } ?: return@mapNotNull null
            val name = head.substringBefore('[').substringBefore(':').trim()
            Line(
                name.substringBefore('.'), name.substringAfter('.'), head.substringAfter('[', "").substringBefore(']').ifEmpty { null },
                head.substringAfter(" : ", "").trim().ifEmpty { null }, body.trim().split(' ').filter { it.isNotEmpty() }, line, start,
            )
        }
    }

    private fun place(path: String, classes: List<RemoteClass> = emptyList()) =
        RemoteFile(path, "shop", "Shop", if (path.endsWith("Service.lines")) "Service" else null, path.endsWith("Test.lines"), classes, onlyClass = "Port".takeIf { path.endsWith("Port.lines") })

    private fun member(line: Line, whole: Boolean = false): RemoteMember {
        val tokens = listOf(line.name) + line.body
        return RemoteMember(
            "${line.cls}#${line.name}()", line.cls, MemberKind.METHOD, "${line.name}()", hashOf(tokens), "Money",
            if ("lib:Http" in line.body) listOf("Calls over HTTP") else emptyList(), line.entry,
            tokens = if (whole) tokens else emptyList(), bodyTokens = if (whole) line.body else emptyList(), code = if (whole) line.text else "",
        )
    }

    private fun parse(path: String, text: String) = place(path, linesOf(text).groupBy { it.cls }.map { (cls, lines) ->
        RemoteClass(cls, null, cls, ClassKind.CLASS, header = listOf("class"), members = lines.map { member(it, whole = true) })
    })

    /** All working code, by id. */
    private fun working(): Map<String, Pair<String, Line>> = buildMap {
        com.intellij.openapi.vfs.VfsUtil.collectChildrenRecursively(root()).filter { handles(it.path) }.sortedBy { it.path }
            .forEach { file -> linesOf(textOf(file)).forEach { put("${it.cls}#${it.name}()", file.path to it) } }
    }

    private fun textOf(file: VirtualFile) = String(file.contentsToByteArray())
    private fun idOf(written: String) = written.trimEnd('?').replace(".", "#") + "()"
    private fun box(found: Pair<String, Line>) = found.let { (path, line) -> RemoteBox(place(path), listOf(RemoteClass(line.cls, null, line.cls, ClassKind.CLASS)), member(line)) }

    private fun <T> trip(question: String, count: Int, answer: (Map<String, Pair<String, Line>>) -> T): T {
        broken?.let { throw ChangesException(it) }
        assertNoReadAccess()
        trips += "$question $count"
        return answer(working())
    }

    /** Holding the read lock while another program thinks would block typing. */
    private fun assertNoReadAccess() = check(!com.intellij.openapi.application.ApplicationManager.getApplication().isReadAccessAllowed)

    override suspend fun read(project: Project, versions: List<RemoteVersion>) = trip("read", versions.size) { _ ->
        versions.map { version ->
            val text = version.text ?: root().fileSystem.findFileByPath(version.path)?.let(::textOf)
            text?.let { parse(version.path, it) }
        }
    }

    override suspend fun startAt(project: Project, file: VirtualFile, offset: Int): CaretStart = trip("start", 1) { _ ->
        val lines = linesOf(textOf(file))
        lines.firstOrNull { offset in it.offset..it.offset + it.text.length }?.let { CaretStart.Member("${it.cls}#${it.name}()") }
            ?: if (lines.isEmpty()) CaretStart.Nothing else CaretStart.Choose(lines.map { CaretStart.Option("${it.cls}#${it.name}()", "${it.name}()", it.offset) })
    }

    override suspend fun members(project: Project, ids: List<String>) = trip("members", ids.size) { all -> ids.map { all[it]?.let(::box) } }

    override suspend fun calls(project: Project, ids: List<String>): List<RemoteCalls?> {
        gate?.await()
        return callsOf(ids)
    }

    private fun callsOf(ids: List<String>) = trip("calls", ids.size) { all ->
        ids.map { id ->
            val line = all[id]?.second ?: return@map null
            RemoteCalls(
                line.body.mapIndexedNotNull { i, word ->
                    val to = all[idOf(word)] ?: return@mapIndexedNotNull null
                    RemoteCall(box(to), EdgeKind.CALLS, i + 1, null, listOf(CallSite(1)), if (word.endsWith("?")) Certainty.POSSIBLE else Certainty.EXACT)
                },
                line.body.filter { it.startsWith("gone:") }.map { UnresolvedCall(id, it, 1) },
                line.body.filter { it.startsWith("lib:") }.map { it.removePrefix("lib:") },
            )
        }
    }

    override suspend fun callers(project: Project, ids: List<String>, limit: Int) = trip("callers", ids.size) { all ->
        ids.map { id ->
            val parent = (all[id] ?: return@map null).second.implements?.let(::idOf)
            RemoteCallers(all.values.filter { (_, line) -> line.body.any { idOf(it) == id || idOf(it) == parent } }.map(::box), setOfNotNull(parent))
        }
    }

    override suspend fun implementations(project: Project, ids: List<String>, limit: Int) = trip("implementations", ids.size) { all ->
        ids.map { id -> if (id !in all) null else all.values.filter { it.second.implements?.let(::idOf) == id }.map(::box).let { RemoteImplementations(it.size, it) } }
    }

    override suspend fun locate(project: Project, id: String): Location? = trip("locate", 1) { all ->
        val (path, line) = all[id] ?: all.values.firstOrNull { it.second.cls == id } ?: return@trip null
        root().fileSystem.findFileByPath(path)?.let { Location(it, line.offset) }
    }
}

class RemoteLanguageTest : JavaCodeInsightFixtureTestCase() {
    private val program = Program { root }
    private val root get() = myFixture.tempDirFixture.getFile(".")!!
    private val builder by lazy { MapBuilder(project) }

    private val before = "Till.pay [POST /pay] = Till.fee\nTill.fee =\nTill.old = Till.fee\n"
    private val now = "Till.pay [POST /pay] = Till.fee Port.send lib:Http gone:x\nTill.fee =\nTill.refund = Port.send\n"

    override fun setUp() {
        super.setUp()
        REMOTE_LANGUAGES.point.registerExtension(program, testRootDisposable)
        myFixture.addFileToProject("shop/TillService.lines", now)
        myFixture.addFileToProject("shop/Port.lines", "Port.send =\nMail.send : Port.send = Mail.queue\nMail.queue =\n")
        myFixture.addFileToProject("shop/TillTest.lines", "TillTest.pays = Till.pay lib:Http\n")
    }

    private fun till(new: Version? = Version.Working) = FileChange("shop/TillService.lines", "shop/TillService.lines", Version.Text(before), new)

    fun `test changes, calls, callers and implementations`() {
        val map = map(till())
        assertEquals(
            mapOf(
                "Till#pay()" to Status.CHANGED, "Till#refund()" to Status.NEW, "Till#old()" to Status.DELETED, "Till#fee()" to Status.EXISTING,
                "Port#send()" to Status.EXISTING, "Mail#send()" to Status.EXISTING, "TillTest#pays()" to Status.EXISTING,
            ),
            map.members.associate { it.id to it.status },
        )
        assertEquals(
            setOf("Till#pay() Till#fee() EXACT", "Till#pay() Port#send() EXACT", "Till#refund() Port#send() EXACT", "TillTest#pays() Till#pay() EXACT", "Port#send() Mail#send() POSSIBLE"),
            arrows(map),
        )
        val pay = map.members.single { it.id == "Till#pay()" }
        assertEquals(1, pay.callerCount)
        assertEquals(listOf("Http"), pay.libraryCalls)
        assertEquals("Money", pay.returns)
        assertEquals(listOf("Calls over HTTP"), pay.attention?.reasons)
        assertEquals(listOf("gone:x"), map.unresolved.map { it.text })
        assertEquals(1, map.members.single { it.id == "Port#send()" }.implementationCount)
        assertTrue("Lines" in map.languages && "Lines" in languageNames() && canMap("a.lines"))
    }

    fun `test files say where they belong, and tests are not judged`() {
        val map = map(till())
        val file = map.files.single { it.path == "shop/TillService.lines" }
        assertEquals(listOf("shop", "Shop", "Service", Status.CHANGED), listOf(file.packageName, file.module, file.layer, file.status))
        assertTrue(map.files.single { it.path == "shop/TillTest.lines" }.test)
        assertEquals(mapOf("shop/Port.lines" to "Port"), map.files.filter { it.onlyClass != null }.associate { it.path to it.onlyClass })
        assertNull(map.members.single { it.id == "TillTest#pays()" }.attention)
    }

    fun `test it shares a map with code the IDE reads`() {
        myFixture.addFileToProject("shop/Pay.java", "package shop;\npublic class Pay {\n    void run() { check(); }\n    void check() { }\n}\n")
        val java = FileChange("shop/Pay.java", "shop/Pay.java", null, Version.Working)
        val map = map(java, till())
        assertTrue(map.edges.any { it.from == "shop.Pay#run()" && it.to == "shop.Pay#check()" } && "Till#pay() Port#send() EXACT" in arrows(map))
        assertEquals(map(till()).members.toSet(), map.members.filter { "Pay" !in it.classId }.toSet())
    }

    fun `test a file that moved to the other kind of code is one deleted and one new`() {
        myFixture.addFileToProject("shop/Pay.java", "package shop;\npublic class Pay { void run() { } }")
        val map = map(FileChange("shop/Pay.lines", "shop/Pay.java", Version.Text("Pay.go =\n"), Version.Working))
        assertEquals(mapOf("shop/Pay.lines" to Status.DELETED, "shop/Pay.java" to Status.NEW), map.files.associate { it.path to it.status })
        assertEquals(mapOf("Pay#go()" to Status.DELETED, "shop.Pay#run()" to Status.NEW), map.members.associate { it.id to it.status })
    }

    fun `test a method deleted from a renamed class is drawn in the new class`() {
        myFixture.addFileToProject("shop/Desk.lines", "Desk.open = Till.fee\n")
        val map = map(FileChange("shop/Desk.lines", "shop/Desk.lines", Version.Text("Shelf.open = Till.fee\nShelf.close = Till.pay\n"), Version.Working))
        val gone = map.members.single { it.status == Status.DELETED }
        assertEquals(listOf("Shelf#close()", "Desk"), listOf(gone.id, gone.classId))
        assertEquals(emptyList<String>(), map.members.map { it.classId } - map.classes.map { it.id }.toSet())
    }

    fun `test the caret`() {
        val file = root.findFileByRelativePath("shop/TillService.lines")!!
        assertEquals(CaretStart.Member("Till#refund()"), background { builder.startAt(file, now.indexOf("refund")) })
        assertEquals(listOf("pay()", "fee()", "refund()"), (background { builder.startAt(file, now.length) } as CaretStart.Choose).options.map { it.signature })
        val map = background { builder.mapFromCaret(file, 0, ChangeSet(root, listOf(till()), 0)) }.model
        assertEquals("Till#pay()", map.start)
        // One step of callers, two of what it calls, and the single implementation.
        assertEquals(setOf("TillTest#pays()", "Till#pay()", "Till#fee()", "Port#send()", "Mail#send()"), map.members.map { it.id }.toSet())
        assertEquals("the change label is kept", Status.CHANGED, map.members.single { it.id == "Till#pay()" }.status)
    }

    fun `test flows and what no test reaches`() {
        myFixture.addFileToProject("shop/Door.lines", "Door.open [GET /door] = Door.step\nDoor.step = Till.pay\n")
        val map = background { builder.mapChanges(ChangeSet(root, listOf(till()), 0)).also { it.findFlows() } }
        // Nothing leads to the refund, so it is a flow of its own.
        assertEquals(setOf("GET /door", "POST /pay", "Till.refund()"), map.model.flows.map { it.label }.toSet())
        val flow = map.model.flows.single { it.label == "GET /door" }
        assertEquals(listOf("Door#open()", "Door#step()", "Till#pay()", "Till#fee()", "Port#send()", "Mail#send()"), flow.steps)
        assertEquals("Mail.queue has nothing to do with the change, so it is only counted", 1, flow.notFollowed)
        assertEquals(listOf("Till#refund()"), map.model.members.filter { "No test found calling this" in it.attention?.reasons.orEmpty() }.map { it.id })
        assertFalse(map.model.members.any { it.id == "Door#open()" })
        background { map.showFlow(flow.id) }
        assertTrue(arrows(map.model).containsAll(listOf("Door#open() Door#step() EXACT", "Door#step() Till#pay() EXACT")))
    }

    fun `test the map grows`() {
        val map = background { builder.mapChanges(ChangeSet(root, listOf(till()), 0)) }
        assertEquals(listOf("Till.pay()", "Till.refund()"), background { map.listCallers("Port#send()") }.map { it.label }.sorted())
        background { map.addCallees("Mail#send()") }
        assertTrue("Mail#send() Mail#queue() EXACT" in arrows(map.model))
        background { map.addCallers("Mail#send()") }
        assertTrue("through what it implements", "Till#pay() Mail#send() POSSIBLE" in arrows(map.model))
        background { map.addImplementations("Port#send()") }
        assertTrue(map.model.members.single { it.id == "Port#send()" }.implementationsShown)
    }

    fun `test code and places`() {
        val map = background { builder.mapChanges(ChangeSet(root, listOf(till()), 0)) }
        val source = background { map.sourceOf("Till#pay()") }!!
        assertEquals("Lines", source.language)
        assertEquals("Till.pay [POST /pay] = Till.fee Port.send lib:Http gone:x", source.code)
        assertEquals(listOf("Till.fee(): Money", "Port.send(): Money"), source.calls.map { it.label })
        assertNull("deleted code is not in the working file", background { map.sourceOf("Till#old()") })
        assertEquals(now.indexOf("Till.refund"), background { map.locate("Till#refund()") }!!.offset)
        assertEquals(0, background { map.locate("Till") }!!.offset)
        assertEquals("shop/TillService.lines", background { map.locate("shop/TillService.lines") }!!.file.path.removePrefix(root.path + "/"))
        // Edited since the map was drawn.
        myFixture.saveText(root.findFileByRelativePath("shop/TillService.lines")!!, now.replace("lib:Http", ""))
        assertNull(background { map.sourceOf("Till#pay()") })
    }

    fun `test a staged version is what is compared and shown`() {
        val staged = before.replace("Till.old = Till.fee", "Till.old = Till.fee lib:Http")
        val map = background { builder.mapChanges(ChangeSet(root, listOf(till(Version.Text(staged))), 0)) }
        assertEquals(listOf("Till#old()"), map.model.members.filter { it.status != Status.EXISTING }.map { it.id })
        assertEquals("Till.old = Till.fee lib:Http", background { map.sourceOf("Till#old()") }!!.code)
    }

    fun `test many methods take few trips`() {
        fun many(body: String) = (1..60).joinToString("") { "Big.m$it = $body Big.m${it % 60 + 1}\n" }
        myFixture.addFileToProject("shop/Big.lines", many("Till.fee"))
        program.trips.clear()
        val map = background { builder.mapChanges(ChangeSet(root, listOf(FileChange("shop/Big.lines", "shop/Big.lines", Version.Text(many("")), Version.Working)), 0)) }
        assertEquals(60, map.model.members.count { it.status == Status.CHANGED })
        assertTrue(program.trips.toString(), program.trips.size <= 8)
        background { map.findFlows() }
        assertTrue(program.trips.toString(), program.trips.size <= 14)
    }

    fun `test a program that cannot answer says why`() {
        program.broken = "Rider is still loading the solution."
        assertEquals(program.broken, failure(till()))
    }

    fun `test a file that cannot be read is not shown as deleted`() {
        assertEquals("Lines code could not be read: Gone.lines", failure(FileChange("shop/Gone.lines", "shop/Gone.lines", Version.Text(before), Version.Working)))
    }

    private fun failure(change: FileChange) = generateSequence(runCatching { map(change) }.exceptionOrNull()) { it.cause }.filterIsInstance<ChangesException>().first().message
    private fun arrows(map: MapModel) = map.edges.map { "${it.from} ${it.to} ${it.certainty}" }.toSet()
    private fun map(vararg changes: FileChange) = background { builder.mapChanges(ChangeSet(root, changes.toList(), 0)) }.model
    private fun <T> background(action: suspend () -> T): T =
        PlatformTestUtil.waitForFuture(CoroutineScope(Dispatchers.Default).async { action() }.asCompletableFuture(), 60_000)
}
