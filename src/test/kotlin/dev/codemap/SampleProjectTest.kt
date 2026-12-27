package dev.codemap

import com.intellij.openapi.application.ReadAction
import com.intellij.openapi.application.WriteAction
import com.intellij.openapi.projectRoots.JavaSdk
import com.intellij.openapi.roots.ModuleRootModificationUtil
import com.intellij.openapi.projectRoots.ProjectJdkTable
import com.intellij.openapi.util.io.FileUtil
import com.intellij.openapi.vfs.LocalFileSystem
import com.intellij.openapi.vfs.VfsUtil
import com.intellij.openapi.vfs.VirtualFile
import com.intellij.openapi.vfs.newvfs.impl.VfsRootAccess
import com.intellij.psi.PsiManager
import com.intellij.psi.search.GlobalSearchScope
import com.intellij.testFramework.HeavyPlatformTestCase
import com.intellij.testFramework.PlatformTestUtil
import com.intellij.testFramework.PsiTestUtil
import dev.codemap.analysis.CallerSearch
import dev.codemap.analysis.CaretStart
import dev.codemap.analysis.JavaAnalyzer
import dev.codemap.analysis.enclosingMember
import dev.codemap.analysis.findCallers
import dev.codemap.changes.ChangesException
import dev.codemap.changes.GitChangeReader
import dev.codemap.changes.Scope
import dev.codemap.model.Certainty
import dev.codemap.model.EdgeKind
import dev.codemap.model.Status
import dev.codemap.model.MapModel
import dev.codemap.model.MemberKind
import com.intellij.util.concurrency.AppExecutorUtil
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.future.asCompletableFuture
import kotlinx.coroutines.withTimeout
import java.io.File

/**
 * Builds the sample project with its Git history and compares whole maps with results worked out by hand
 * from the sample's source. See `src/test/resources/expected`.
 */
class SampleProjectTest : HeavyPlatformTestCase() {
    private lateinit var root: VirtualFile
    private lateinit var analyzer: JavaAnalyzer
    private lateinit var git: GitChangeReader

    override fun setUp() {
        super.setUp()
        analyzer = JavaAnalyzer(project)
        open(if ("arranged by layer" in name) "by-layer" else "by-feature")
    }

    fun `test all uncommitted changes`() = check("uncommitted", changes(Scope.Uncommitted))

    fun `test staged changes`() = check("staged", changes(Scope.Staged))

    fun `test this branch`() {
        // The base has moved on since the split. Its newer commit touches Catalog and Discount.
        val model = changes(Scope.Branch())
        assertEmpty(model.files.filter { "catalog" in it.path })
        check("branch", model)
    }

    fun `test caret inside a lambda starts from the method around it`() {
        val file = root.findFileByRelativePath("src/main/java/shop/order/service/OrderService.java")!!
        val offset = VfsUtil.loadText(file).indexOf("reserve(line)")
        val start = background { analyzer.startAt(file, offset) }
        assertEquals(CaretStart.Member("shop.order.service.OrderService#placeOrder(OrderRequest)"), start)
        check("caret", background { analyzer.mapFromCaret(file, offset, git.read(Scope.Uncommitted, analyzer::handles)) })
    }

    fun `test this branch without uncommitted changes`() {
        val model = changes(Scope.Branch(includeUncommitted = false))
        assertEquals(
            listOf("OrderService.java", "PaymentMethods.java"),
            model.files.filter { it.status != Status.EXISTING }.map { it.name }.sorted(),
        )
    }

    fun `test a file staged and unstaged is compared as staged`() {
        val model = changes(Scope.Staged)
        val changed = model.members.filter { it.status != Status.EXISTING }.map { it.signature }.sorted()
        assertEquals(listOf("cancel(long)", "cancel(long)", "export(Order)"), changed)
    }

    fun `test a missing base branch is explained`() {
        try {
            changes(Scope.Branch("no-such-branch"))
        } catch (e: Throwable) {
            assertTrue(generateSequence(e) { it.cause }.any { it is ChangesException && "no-such-branch" in it.message!! })
            return
        }
        fail("Expected an error")
    }

    fun `test more callers than the limit are counted and not drawn`() {
        val model = mapAt("src/main/java/shop/common/Text.java", "return value")
        val clean = model.members.single { it.id == model.start }
        // The 12 methods of CustomerForm, and ReceiptSender.receipt.
        assertEquals(13, clean.callerCount)
        assertTrue(clean.callersComplete)
        assertEquals(1, model.members.size)
        assertEmpty(model.edges)
    }

    fun `test recursion is one arrow back to the method`() {
        val model = mapAt("src/main/java/shop/catalog/Category.java", "return parent")
        val depth = model.start!!
        val loop = model.edges.single { it.from == depth && it.to == depth }
        assertEquals("if", loop.context)
        assertEquals(1, model.members.count { it.id == depth })
        assertEquals("isDeep calls it. Its own call is not a caller.", 1, model.members.single { it.id == depth }.callerCount)
    }

    fun `test callers through an interface are possible`() {
        val model = mapAt("src/main/java/shop/order/repository/JdbcOrderRepository.java", "jdbc.update")
        val callers = model.edges.filter { it.to == model.start }
        assertEquals(
            listOf("cancel(long)", "placeOrder(OrderRequest)"), callers.map { it.from.substringAfter('#') }.sorted(),
        )
        assertTrue(callers.all { it.certainty == Certainty.POSSIBLE })
    }

    fun `test caret outside the methods offers a choice`() {
        val file = file("src/main/java/shop/common/Text.java")
        val start = background { analyzer.startAt(file, VfsUtil.loadText(file).indexOf("class Text")) }
        assertEquals(listOf("Text()", "clean(String)"), (start as CaretStart.Choose).options.map { it.signature })
        assertEquals(CaretStart.Nothing, background { analyzer.startAt(file, 0) })
    }

    fun `test method references carry their context`() {
        val model = mapAt("src/main/java/shop/order/service/OrderService.java", "this::lineTotal")
        val edge = model.edges.single { it.from == model.start && it.to.endsWith("lineTotal(OrderLine)") }
        assertEquals("method reference", edge.context)
    }

    fun `test the sample arranged by layer`() {
        val model = changes(Scope.Uncommitted)
        assertEquals(listOf("changed title(long)"), model.members.filter { it.status != Status.EXISTING }.map { "${name(it.status)} ${it.signature}" })
        val calls = model.edges.filter { it.kind == EdgeKind.CALLS }.map { "${it.from} -> ${it.to}".replace("library.", "") }
        assertEquals(
            listOf(
                "controller.BookController#show(long) -> service.BookService#title(long)",
                "service.BookService#title(long) -> repository.BookRepository#load(long)",
            ),
            calls.sorted(),
        )
    }

    fun `test a caller search that stops at its limit says so`() {
        val file = file("src/main/java/shop/common/Text.java")
        val offset = VfsUtil.loadText(file).indexOf("return value")
        val search = ReadAction.nonBlocking<CallerSearch> {
            val clean = enclosingMember(PsiManager.getInstance(project).findFile(file)!!.findElementAt(offset)!!)!!
            findCallers(clean, GlobalSearchScope.projectScope(project), limit = 5) { true }
        }.inSmartMode(project).submit(AppExecutorUtil.getAppExecutorService())
        val result = PlatformTestUtil.waitForFuture(search, 60_000)
        assertFalse(result.complete)
        assertEquals(5, result.callers.size)
    }

    fun `test analysis can be cancelled`() {
        // Far more work than fits in the time limit, so it only ends if cancelling works.
        val started = CompletableDeferred<Unit>()
        val job = CoroutineScope(Dispatchers.Default).async {
            val read = git.read(Scope.Branch(), analyzer::handles)
            started.complete(Unit)
            repeat(1_000) { analyzer.mapChanges(read) }
        }
        background { started.await() }
        background { withTimeout(5_000) { job.cancelAndJoin() } }
        assertTrue(job.isCancelled)
    }

    private fun file(path: String) = root.findFileByRelativePath(path)!!

    private fun mapAt(path: String, text: String): MapModel {
        val file = file(path)
        val offset = VfsUtil.loadText(file).indexOf(text)
        return background { analyzer.mapFromCaret(file, offset, git.read(Scope.Uncommitted, analyzer::handles)) }
    }

    private fun changes(scope: Scope) = background { analyzer.mapChanges(git.read(scope, analyzer::handles)) }

    private fun check(name: String, model: MapModel) {
        val expected = File(System.getProperty("codemap.expected"), "$name.json").readText()
        assertEquals(expected.trim(), describe(model))
    }

    private fun open(sample: String) {
        val folder = FileUtil.createTempDirectory("codemap", sample, true).canonicalFile
        val build = ProcessBuilder("sh", File(System.getProperty("codemap.samples"), "build.sh").path, sample, folder.path)
            .redirectErrorStream(true).start()
        val output = build.inputStream.bufferedReader().readText()
        assertEquals(output, 0, build.waitFor())

        root = LocalFileSystem.getInstance().refreshAndFindFileByIoFile(folder)!!
        VfsUtil.markDirtyAndRefresh(false, true, true, root)
        PsiTestUtil.addContentRoot(module, root)
        PsiTestUtil.addSourceRoot(module, root.findFileByRelativePath("src/main/java")!!)
        root.findFileByRelativePath("src/test/java")?.let { PsiTestUtil.addSourceRoot(module, it, true) }
        val home = System.getProperty("java.home")
        VfsRootAccess.allowRootAccess(testRootDisposable, home)
        val jdk = JavaSdk.getInstance().createJdk("test", home, false)
        WriteAction.runAndWait<Throwable> { ProjectJdkTable.getInstance().addJdk(jdk, testRootDisposable) }
        ModuleRootModificationUtil.setModuleSdk(module, jdk)
        git = GitChangeReader(project, root)
    }

    /** Runs off the interface thread, as the plugin does, while that thread stays free. */
    private fun <T> background(action: suspend () -> T): T = PlatformTestUtil.waitForFuture(
        CoroutineScope(Dispatchers.Default).async { action() }.asCompletableFuture(), 120_000,
    )

    private fun describe(model: MapModel): String {
        fun String.quoted() = "\"" + replace("\\", "\\\\").replace("\"", "\\\"") + "\""
        fun list(name: String, lines: List<String>) =
            if (lines.isEmpty()) "  \"$name\": []" else lines.sorted().joinToString(",\n", "  \"$name\": [\n", "\n  ]") { "    " + it.quoted() }

        val files = model.files.map { "${it.path}: ${name(it.status)}" + (if (it.alsoUnstaged) ", also unstaged" else "") + if (it.test) ", test" else "" }
        val classes = model.classes.map { "${it.id}: ${name(it.kind)}, ${name(it.status)}" + it.parentClassId?.let { p -> ", in $p" }.orEmpty() }
        val members = model.members.map {
            buildString {
                append(name(it.kind)).append(' ').append(it.id)
                if (it.kind == MemberKind.FIELD || it.kind == MemberKind.PROPERTY) append(" [${it.signature}]")
                append(": ").append(name(it.status))
                it.renamedFrom?.let { old -> append(", renamed from $old") }
                it.callerCount?.let { n -> append(", $n callers") }
                if (it.implementationCount > 0) append(", ${it.implementationCount} implementations")
                if (it.libraryCalls.isNotEmpty()) append(", library " + it.libraryCalls.joinToString(" + "))
            }
        }
        val edges = model.edges.map {
            val notes = listOfNotNull("possible".takeIf { _ -> it.certainty == Certainty.POSSIBLE }, it.context)
            "${name(it.kind)} ${it.from} -> ${it.to}: " +
                (listOf(it.order.toString()) + notes + (listOf("lines") + it.callSites.map { s -> s.line }).joinToString(" ")).joinToString(", ")
        }
        val unresolved = model.unresolved.map { "${it.from}: ${it.text}, line ${it.line}" }
        return listOf(
            "  \"start\": " + (model.start?.quoted() ?: "null"),
            list("files", files), list("classes", classes), list("members", members), list("edges", edges), list("unresolved", unresolved),
        ).joinToString(",\n", "{\n", "\n}")
    }

    private fun name(value: Enum<*>) = value.name.lowercase()
}
