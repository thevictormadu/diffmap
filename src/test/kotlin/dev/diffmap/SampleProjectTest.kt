package dev.diffmap

import com.intellij.configurationStore.deserialize
import com.intellij.configurationStore.serialize
import com.intellij.openapi.application.PathManager
import com.intellij.openapi.application.ReadAction
import com.intellij.openapi.application.WriteAction
import com.intellij.openapi.command.WriteCommandAction
import com.intellij.openapi.fileEditor.FileDocumentManager
import com.intellij.openapi.projectRoots.JavaSdk
import com.intellij.openapi.roots.ModuleRootModificationUtil
import com.intellij.openapi.projectRoots.ProjectJdkTable
import com.intellij.openapi.util.io.FileUtil
import com.intellij.openapi.vcs.ProjectLevelVcsManager
import com.intellij.openapi.vcs.VcsDirectoryMapping
import com.intellij.openapi.vfs.LocalFileSystem
import com.intellij.openapi.vfs.VfsUtil
import com.intellij.openapi.vfs.VirtualFile
import com.intellij.openapi.vfs.newvfs.impl.VfsRootAccess
import com.intellij.ide.highlighter.JavaFileType
import com.intellij.psi.PsiJavaFile
import com.intellij.psi.PsiManager
import com.intellij.psi.PsiMethod
import com.intellij.psi.search.FileTypeIndex
import com.intellij.psi.search.GlobalSearchScope
import com.intellij.testFramework.HeavyPlatformTestCase
import com.intellij.testFramework.PlatformTestUtil
import com.intellij.testFramework.PsiTestUtil
import dev.diffmap.analysis.REMOTE_LANGUAGES
import dev.diffmap.analysis.CallerSearch
import dev.diffmap.analysis.DiffMap
import dev.diffmap.analysis.CaretStart
import dev.diffmap.analysis.MapBuilder
import dev.diffmap.analysis.classesIn
import dev.diffmap.analysis.enclosingMember
import dev.diffmap.analysis.findCallers
import dev.diffmap.analysis.findCallersTogether
import dev.diffmap.analysis.membersOf
import dev.diffmap.changes.ChangesException
import dev.diffmap.changes.GitChangeReader
import dev.diffmap.changes.Scope
import dev.diffmap.model.Certainty
import dev.diffmap.model.EdgeKind
import dev.diffmap.model.Status
import dev.diffmap.model.MapFlow
import dev.diffmap.attention.UNTESTED
import dev.diffmap.loading.ProjectLoading
import dev.diffmap.model.MapModel
import dev.diffmap.model.MemberKind
import com.intellij.ui.awt.RelativePoint
import com.intellij.util.concurrency.AppExecutorUtil
import com.intellij.openapi.util.Disposer
import dev.diffmap.explain.Connection
import dev.diffmap.explain.ExplanationProvider
import dev.diffmap.explain.FakeProvider
import dev.diffmap.explain.Preview
import dev.diffmap.explain.Tool
import dev.diffmap.view.PictureExplanation
import dev.diffmap.ui.DiffMapListener
import dev.diffmap.ui.Automatic
import com.intellij.openapi.editor.markup.HighlighterLayer
import com.intellij.openapi.fileEditor.FileEditorManager
import com.intellij.openapi.fileEditor.TextEditor
import com.intellij.openapi.util.TextRange
import com.intellij.diff.contents.DocumentContent
import com.intellij.diff.requests.SimpleDiffRequest
import com.intellij.diff.util.DiffUserDataKeys
import com.intellij.diff.util.Side
import com.intellij.openapi.editor.EditorFactory
import com.intellij.openapi.editor.EditorKind
import dev.diffmap.ui.DiffMapService
import dev.diffmap.ui.WalkBar
import dev.diffmap.ui.walkCard
import dev.diffmap.review.reviewablesOf
import dev.diffmap.ui.ExplainSettings
import dev.diffmap.ui.explainItems
import dev.diffmap.ui.HintLink
import dev.diffmap.ui.ReviewState
import dev.diffmap.ui.Start
import dev.diffmap.ui.SummaryView
import dev.diffmap.view.Picture
import dev.diffmap.view.Projection
import dev.diffmap.view.Toggles
import dev.diffmap.view.deletedRow
import dev.diffmap.view.unchangedRow
import dev.diffmap.walk.Choice
import dev.diffmap.walk.describe
import git4idea.repo.GitRepositoryChangeListener
import git4idea.repo.GitRepository
import git4idea.repo.GitRepositoryManager
import com.intellij.util.ui.UIUtil
import javax.swing.JButton
import javax.swing.JPanel
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.future.asCompletableFuture
import kotlinx.coroutines.withTimeout
import java.awt.Point
import java.io.File
import javax.swing.JLabel

/**
 * Builds the sample project with its Git history and compares whole maps with results worked out by hand
 * from the sample's source. See `src/test/resources/expected`.
 */
class SampleProjectTest : HeavyPlatformTestCase() {
    private lateinit var root: VirtualFile
    private lateinit var analyzer: MapBuilder
    private lateinit var git: GitChangeReader

    override fun setUp() {
        super.setUp()
        analyzer = MapBuilder(project)
        open(
            when {
                "arranged by layer" in name -> "by-layer"
                "TypeScript" in name -> "web"
                "Python" in name -> "python"
                "Groovy" in name -> "groovy"
                "in Kotlin" in name -> "kotlin"
                "Java and Kotlin" in name -> "mixed"
                else -> "by-feature"
            },
        )
    }

    fun `test all uncommitted changes`() = check("uncommitted", changes(Scope.Uncommitted))

    fun `test changes in Kotlin`() = check("kotlin", changes(Scope.Uncommitted))

    fun `test changes in Java and Kotlin`() = check("mixed", changes(Scope.Uncommitted))

    fun `test changes in Groovy`() {
        val changes = background { git.read(Scope.Uncommitted, analyzer::handles) }
        assertEquals("build.gradle is counted, not mapped", 1, changes.otherFiles)
        check("groovy", background { analyzer.mapChanges(changes) }.model)
    }

    fun `test changes in JavaScript and TypeScript`() {
        val changes = background { git.read(Scope.Uncommitted, analyzer::handles) }
        assertEquals("package.json is counted, not mapped", 1, changes.otherFiles)
        check("web", background { analyzer.mapChanges(changes) }.model)
    }

    fun `test staged changes in TypeScript give the same map`() {
        assertEquals(0, ProcessBuilder("git", "add", "-A").directory(File(root.path)).start().waitFor())
        check("web", changes(Scope.Staged))
    }

    fun `test changes in Python`() {
        val changes = background { git.read(Scope.Uncommitted, analyzer::handles) }
        assertEquals(0, changes.otherFiles)
        check("python", background { analyzer.mapChanges(changes) }.model)
    }

    fun `test staged changes in Python give the same map`() {
        assertEquals(0, ProcessBuilder("git", "add", "-A").directory(File(root.path)).start().waitFor())
        check("python", changes(Scope.Staged))
    }

    // Worked out by hand from the sample's source.
    fun `test flows and tests in Python`() {
        val map = openChanges(Scope.Uncommitted)
        background { map.findFlows() }
        val labels = map.model.flows.map { it.label }
        for (label in listOf("POST /books", "POST /charge", "Runs start.py")) assertTrue("$label in $labels", label in labels)
        assertEquals(
            listOf("charge(account, days)", "close(till)", "fee(days: int)", "keep()", "load(url: str, target: Shelf)", "print_total(name)", "take(amount)", "top-level code"),
            map.model.members.filter { "No test found calling this" in it.attention?.reasons.orEmpty() }.map { it.signature }.sorted(),
        )
        fun reasons(name: String) = map.model.members.single { it.id.endsWith("$name") }.attention?.reasons.orEmpty() - "No test found calling this"
        assertEquals("add no longer checks the title", listOf("Validation removed"), reasons(":Shelf#add"))
        assertEquals(listOf("Calls over HTTP"), reasons("shelf.py#load"))
        assertEquals(listOf("Uses files"), reasons("#keep"))
        assertEquals("the check for no account is gone too", listOf("Error turned into null", "Validation removed"), reasons("till.py#charge"))
        assertEquals(listOf("Starts a process"), reasons("#print_total"))
        assertEquals(emptyList<String>(), reasons("#fee"))
    }

    // Worked out by hand from the sample's source.
    fun `test flows and tests in TypeScript`() {
        val map = openChanges(Scope.Uncommitted)
        background { map.findFlows() }
        val labels = map.model.flows.map { it.label }
        for (label in listOf("GET /books/:id", "POST /books", "DELETE /shelf/:id", "Loads start.js", "Loads server.ts")) assertTrue("$label in $labels", label in labels)
        assertEquals(
            listOf("fee(days)", "charge(account, days)", "BookRow({ })", "clear()", "load(url: string)", "top-level code").sorted(),
            map.model.members.filter { "No test found calling this" in it.attention?.reasons.orEmpty() }.map { it.signature }.sorted(),
        )
        fun reasons(name: String) = map.model.members.single { it.id.endsWith("#$name") }.attention?.reasons.orEmpty() - "No test found calling this"
        assertEquals("add no longer checks the title", listOf("Validation removed"), reasons("add"))
        assertEquals(listOf("Uses browser storage"), reasons("clear"))
        assertEquals(listOf("Calls over HTTP"), reasons("load"))
        assertEquals(listOf("Empty catch block"), reasons("top-level code"))
    }

    fun `test staged changes in Groovy give the same map`() {
        assertEquals(0, ProcessBuilder("git", "add", "-A").directory(File(root.path)).start().waitFor())
        check("groovy", changes(Scope.Staged))
    }

    fun `test a Spock test in Groovy counts as a test of Java and Kotlin`() {
        val map = openChanges(Scope.Uncommitted)
        background { map.findFlows() }
        val untested = map.model.members.filter { "No test found calling this" in it.attention?.reasons.orEmpty() }.map { it.id }.toSet()
        val own = setOf("cinema.Till#charge(long)", "cinema.Seats#free(Int)")
        assertEquals(emptySet<String>(), untested intersect own)
        // Nothing in the specification reaches these.
        assertTrue(untested.toString(), setOf("cinema.Till#giveBack(String)", "cinema.BoxOffice#refund(def)").all { it in untested })
        val labels = map.model.flows.map { it.label }
        assertTrue(labels.toString(), "POST /shows/{title}" in labels && "main: report.groovy" in labels)
    }

    fun `test caret in Groovy`() {
        val office = file("src/main/groovy/cinema/BoxOffice.groovy")
        fun startAt(text: String) = background { analyzer.startAt(office, VfsUtil.loadText(office).indexOf(text)) }
        assertEquals(CaretStart.Member("cinema.BoxOffice#refundAll(List<Show>)"), startAt("show.label"))
        assertTrue(startAt("Till till\n") is CaretStart.Choose)
        // The caret on a Java method finds what calls it from Groovy, and one untyped call that may.
        val back = mapAt("src/main/java/cinema/Till.java", "total -= price")
        assertEquals(listOf(Certainty.POSSIBLE), back.edges.filter { it.to == back.start }.map { it.certainty })
    }

    fun `test staged changes in Kotlin give the same map`() {
        assertEquals(0, ProcessBuilder("git", "add", "-A").directory(File(root.path)).start().waitFor())
        check("kotlin", changes(Scope.Staged))
    }

    fun `test caret in Kotlin`() {
        val service = file("src/main/kotlin/bakery/order/CakeService.kt")
        fun startAt(text: String) = background { analyzer.startAt(service, VfsUtil.loadText(service).indexOf(text)) }
        assertEquals(CaretStart.Member("bakery.order.CakeService#orderAll(List<Cake>, (Long) -> Unit)"), startAt("done(order"))
        val euros = mapAt("src/main/kotlin/bakery/common/Money.kt", "CENTS}")
        assertEquals("Long.euros()", euros.members.single { it.id == euros.start }.signature)
        assertTrue(euros.edges.any { it.from == "bakery.cake.Cake#label" && it.to == euros.start })
    }

    fun `test flows through Java and Kotlin`() {
        val map = openChanges(Scope.Uncommitted)
        background { map.findFlows() }
        val flow = map.model.flows.single { "/repair" in it.label }
        assertEquals("GET /repair", flow.label)
        // `service.repair(TextKt.clean(plate))` cleans first.
        assertEquals(listOf("GarageController#repair(String)", "kt#clean(String)", "GarageService#repair(String)"), steps(flow).take(3))
        assertTrue(steps(flow).toString(), "Places#taken(int)" in steps(flow))
    }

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
        check("caret", background { analyzer.mapFromCaret(file, offset, git.read(Scope.Uncommitted, analyzer::handles)) }.model)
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

    fun `test the window opens, grows, goes back and refreshes`() {
        val service = DiffMapService.of(project)
        val window = Window()
        ProjectLevelVcsManager.getInstance(project).setDirectoryMappings(listOf(VcsDirectoryMapping(root.path, "Git")))
        background { GitRepositoryManager.getInstance(project).updateAllRepositories() }
        fun settle(what: String, done: () -> Boolean) = PlatformTestUtil.waitWithEventsDispatching(what, { !service.busy && done() }, 30)

        service.attach(window)
        settle("No map of the changes") { window.start == null && window.methods.size == 16 }
        assertFalse(service.canGoBack)

        // The flows arrive after the map, and choosing one adds the steps it was missing.
        settle("No flows") { service.model!!.flowsSearched }
        val post = service.model!!.flows.single { it.label == "POST /orders" }
        val first = post.steps.first()
        assertFalse(first in window.methods)
        service.chooseFlow(post.id)
        settle("The flow is not shown") { first in window.methods }
        assertEquals(first, window.selected)
        assertTrue(window.methods.containsAll(post.steps))
        service.refresh()
        settle("The flow is not kept") { !service.stale && first in window.methods && service.options.flow == post.id }
        service.chooseFlow(null)
        assertNull(service.options.flow)
        service.mapChanges(Scope.Uncommitted)
        settle("No new map") { service.model!!.flowsSearched && window.methods.size == 16 }

        // A method with no changes at all.
        val pay = "shop.payment.CardPayment#pay(long)"
        service.startFrom(pay)
        settle("No map from the method") { window.start == pay }
        assertEquals("The start is selected", pay, window.selected)
        assertTrue(service.canGoBack)
        val before = window.methods
        val placeOrder = "shop.order.service.OrderService#placeOrder(OrderRequest)"
        service.showCallees(placeOrder, nowhere)
        service.showCallers(placeOrder, nowhere)
        settle("Two quick steps must both be added") {
            window.methods.containsAll(listOf("shop.order.service.OrderService#validate(OrderRequest)", "shop.order.controller.OrderController#create(OrderRequest)"))
        }
        assertTrue(window.methods.containsAll(before))

        service.back()
        assertEquals(16, window.methods.size)
        assertFalse("Nothing changed since that map was read", service.stale)
        service.refresh()
        settle("Not refreshed") { !service.stale }
        assertFalse("A refresh is not a step to go back over", service.canGoBack)

        // A search opens what hides the match.
        val field = "shop.notification.ReceiptSender#format"
        assertFalse(field in window.members)
        service.reveal(service.find("FORMAT").single())
        assertTrue(field in window.members)
        assertEquals(field, window.selected)

        // A commit made outside the IDE, which it notices when it next reads the Git folder.
        val commit = ProcessBuilder("git", "-c", "user.name=Test", "-c", "user.email=test@example.com", "commit", "-qm", "Outside")
            .directory(File(root.path)).start()
        assertEquals(0, commit.waitFor())
        VfsUtil.markDirtyAndRefresh(false, true, true, root.findChild(".git"))
        PlatformTestUtil.waitWithEventsDispatching("The commit was not noticed", { service.stale }, 10)
        service.refresh()
        settle("Not refreshed after the commit") { !service.stale && window.methods.size < 16 }

        val file = file("src/main/java/shop/payment/PaymentClient.java")
        WriteCommandAction.runWriteCommandAction(project) { FileDocumentManager.getInstance().getDocument(file)!!.insertString(0, "// edited\n") }
        PlatformTestUtil.waitWithEventsDispatching("The edit was not noticed", { service.stale }, 10)
        service.refresh()
        service.cancel()
        assertTrue("Cancelling a refresh keeps the warning", service.stale)
    }

    fun `test a map drawn while the project loads says so and is completed afterwards`() {
        val service = DiffMapService.of(project)
        val loading = ProjectLoading.of(project)
        val window = Window()
        ProjectLevelVcsManager.getInstance(project).setDirectoryMappings(listOf(VcsDirectoryMapping(root.path, "Git")))
        background { GitRepositoryManager.getInstance(project).updateAllRepositories() }
        fun settle(what: String, done: () -> Boolean) = PlatformTestUtil.waitWithEventsDispatching(what, { !service.busy && done() }, 30)
        fun untested() = service.model!!.members.filter { UNTESTED in it.attention?.reasons.orEmpty() }.map { it.id }

        service.attach(window)
        settle("No map") { service.model?.flowsSearched == true }
        val really = untested()
        assertFalse("The sample has methods without a test", really.isEmpty())
        assertNull("Nothing to say about a project that is loaded", service.loadNote)

        // Drawn during loading.
        loading.started("a")
        settle("Loading is not noticed") { service.loadNote != null }
        assertFalse("The map was drawn before", "missing" in service.loadNote!!.text)
        service.mapChanges(Scope.Uncommitted)
        settle("No map during loading") { service.model?.flowsSearched == true && "calls may be missing" in service.loadNote?.text.orEmpty() }
        assertEquals("Not finding a test means nothing yet", emptyList<String>(), untested())
        assertFalse(service.loadNote!!.canRefresh)
        assertTrue(service.waitsForLoading)

        // Nothing was done with it, so it is drawn again by itself.
        loading.ended("a", true)
        settle("The map is not completed") { service.loadNote == null && service.model?.flowsSearched == true }
        assertEquals(really, untested())
        assertFalse(service.waitsForLoading)

        // A map that was used stays as it is until the developer asks.
        loading.started("a")
        settle("Loading is not noticed again") { service.loadNote != null }
        service.mapChanges(Scope.Uncommitted)
        settle("No second map") { service.model?.flowsSearched == true && "calls may be missing" in service.loadNote?.text.orEmpty() }
        val model = service.model
        service.used()
        loading.ended("a", true)
        settle("Refresh is not offered") { service.loadNote?.canRefresh == true }
        assertSame("The map was replaced", model, service.model)
        service.refresh()
        settle("Refresh does not complete it") { service.loadNote == null && service.model?.flowsSearched == true }
        assertEquals(really, untested())

        // Loading that fails does not leave the map waiting.
        loading.started("a")
        settle("Loading is not noticed a third time") { service.loadNote != null }
        service.mapChanges(Scope.Uncommitted)
        settle("No third map") { service.model?.flowsSearched == true && "calls may be missing" in service.loadNote?.text.orEmpty() }
        loading.ended("a", false)
        settle("The failure is not shown") { "failed or was cancelled" in service.loadNote?.text.orEmpty() }
        assertEquals(emptyList<String>(), untested())
        assertFalse("The AI tool can still be asked", service.waitsForLoading)
        loading.started("a")
        loading.ended("a", true)
        settle("A later success is not noticed") { service.loadNote == null && service.model?.flowsSearched == true }
        assertEquals(really, untested())
    }

    fun `test a step that shows nothing new says why, and can show what is hidden`() {
        val service = DiffMapService.of(project)
        val window = Window()
        val told = mutableListOf<Pair<String, HintLink?>>()
        service.tell = { text, link, _ -> told += text to link }
        ProjectLevelVcsManager.getInstance(project).setDirectoryMappings(listOf(VcsDirectoryMapping(root.path, "Git")))
        background { GitRepositoryManager.getInstance(project).updateAllRepositories() }
        fun settle(what: String, done: () -> Boolean) = PlatformTestUtil.waitWithEventsDispatching(what, { !service.busy && done() }, 30)
        service.attach(window)
        settle("No map") { service.model?.flowsSearched == true }

        // Every step on the map is tried. Each either shows something new or gives a reason.
        val reasons = mutableSetOf<String>()
        for (id in window.methods.toList()) for (callers in listOf(true, false)) {
            val member = window.picture!!.members.singleOrNull { it.id == id } ?: continue
            if (!(if (callers) member.moreCallers else member.moreCallees)) continue
            val before = window.picture!!.edges.map { it.id }.toSet()
            told.clear()
            if (callers) service.showCallers(id, nowhere) else service.showCallees(id, nowhere)
            settle("The step does not end") { true }
            val added = window.picture!!.edges.map { it.id }.toSet() - before
            assertTrue("$id: ${told.map { it.first }} and $added", added.isNotEmpty() || told.size == 1)
            val (text, link) = told.singleOrNull() ?: continue
            reasons += text.substringBefore(' ')
            assertEquals(text, "hidden in View" in text, link != null)
            if (link == null) continue
            val members = window.members
            link.run()
            assertTrue("Show them shows nothing for $id", (window.members - members).isNotEmpty())
            service.toggleHidden(id, callers)
            assertEquals("They can be hidden again", members, window.members)
        }
        assertTrue("$reasons", reasons.isNotEmpty())
    }

    fun `test a flow is shown on its own and leaving it brings back the same map`() {
        val service = DiffMapService.of(project)
        val window = Window()
        ProjectLevelVcsManager.getInstance(project).setDirectoryMappings(listOf(VcsDirectoryMapping(root.path, "Git")))
        background { GitRepositoryManager.getInstance(project).updateAllRepositories() }
        fun settle(what: String, done: () -> Boolean) = PlatformTestUtil.waitWithEventsDispatching(what, { !service.busy && done() }, 30)
        service.attach(window)
        settle("No flows") { service.model?.flowsSearched == true }

        // A box collapsed by hand must still be collapsed afterwards.
        val placeOrder = "shop.order.service.OrderService#placeOrder(OrderRequest)"
        val file = "src/main/java/shop/order/service/OrderService.java"
        service.toggle(file)
        assertFalse(placeOrder in window.methods)
        val whole = window.picture!!
        val post = service.model!!.flows.single { it.label == "POST /orders" }
        service.chooseFlow(post.id)
        settle("The flow is not shown") { window.note != null }
        assertEquals("Only the steps, also from the collapsed box", post.steps.toSet(), window.methods)
        val changed = service.model!!.members.count { it.kind == MemberKind.METHOD && it.status != Status.EXISTING && it.id !in post.steps }
        assertTrue(window.note!!, "Showing POST /orders · $changed changed methods not in this flow" in window.note!!)
        assertEquals("The view to explain is the flow", emptyList<String>(), service.unexplained.methods.map { it.id } - post.steps.toSet())

        // A step added inside the flow stays there, and the boxes of the flow are its own.
        val methods = service.model!!.members.filter { it.kind == MemberKind.METHOD }.map { it.id }.toSet()
        val known = service.model!!.edges.first { it.to in post.steps && it.from in methods - post.steps.toSet() }
        assertTrue("Known callers outside the flow are offered", window.picture!!.members.single { it.id == known.to }.moreCallers)
        service.showCallers(known.to, nowhere)
        settle("Nothing was added") { window.methods.size > post.steps.size }
        val added = window.methods - post.steps.toSet()
        assertTrue(window.picture!!.members.filter { it.id in added }.none { m -> m.tags.any { it.kind == "step" } })
        service.toggle(file)
        assertFalse(placeOrder in window.methods)
        service.toggle(file)

        // Given up at once, a flow must leave nothing behind on the whole map.
        service.model!!.flows.forEach { service.chooseFlow(it.id) }

        // Straight to another flow, then back to everything.
        val other = service.model!!.flows.first { it.id != post.id && it.steps.toSet() != post.steps.toSet() }
        service.chooseFlow(other.id)
        settle("The other flow is not shown") { window.methods == other.steps.toSet() }
        service.chooseFlow(null)
        assertEquals(whole.members.map { it.id }, window.picture!!.members.map { it.id })
        assertEquals(whole.files, window.picture!!.files)
        assertEquals(whole.groups, window.picture!!.groups)
        assertEquals(whole.edges.map { it.id }.toSet(), window.arrows)
        assertNull(window.note)

        // What is outside the flow is reached by leaving it, and what is inside is not.
        service.chooseFlow(post.id)
        settle("The flow is not shown again") { window.note != null }
        service.reveal(placeOrder)
        assertNotNull(window.note)
        val outside = service.model!!.members.first { it.kind == MemberKind.METHOD && it.status != Status.EXISTING && it.id !in post.steps }.id
        service.reveal(outside)
        assertNull(window.note)
        assertTrue(outside in window.methods)
        assertEquals(outside, window.selected)

        // Switched off, the rest of the map stays around the flow.
        service.showOnlyFlow(false)
        service.chooseFlow(post.id)
        settle("The flow is not numbered") { window.picture!!.flow != null }
        assertNull(window.note)
        assertTrue(window.methods.containsAll(post.steps + outside))
        service.showOnlyFlow(true)
        assertEquals(post.steps.toSet(), window.methods)
    }

    fun `test a file is one box with its only class, and stays so while more is opened`() {
        // Two classes, of which nothing on the map uses the second.
        val text = File(root.path, "src/main/java/shop/common/Text.java")
        text.appendText("\nclass Unseen {\n}\n")
        val commit = ProcessBuilder("git", "-c", "user.name=Test", "-c", "user.email=test@example.com", "commit", "-qm", "Second class", "--", "src/main/java/shop/common/Text.java")
            .directory(File(root.path)).start()
        assertEquals(0, commit.waitFor())
        VfsUtil.markDirtyAndRefresh(false, true, true, root)
        val service = DiffMapService.of(project)
        val window = Window()
        ProjectLevelVcsManager.getInstance(project).setDirectoryMappings(listOf(VcsDirectoryMapping(root.path, "Git")))
        background { GitRepositoryManager.getInstance(project).updateAllRepositories() }
        fun settle(what: String, done: () -> Boolean) = PlatformTestUtil.waitWithEventsDispatching(what, { !service.busy && done() }, 30)
        service.attach(window)
        settle("No map") { service.model?.flowsSearched == true }
        fun drawn() = window.picture!!.files.associate { it.id to it.only }

        val first = drawn()
        assertEquals("shop.order.controller.OrderController", first["src/main/java/shop/order/controller/OrderController.java"])
        assertNull("It has three classes", first.getValue("src/main/java/shop/order/service/OrderService.java"))
        val shared = "src/main/java/shop/common/Text.java"
        assertTrue("$first", shared in first)
        assertEquals(1, window.picture!!.classes.count { it.fileId == shared })
        assertNull("It has a class that is not shown", first[shared])

        for (id in window.methods.toList()) {
            service.showCallers(id, nowhere)
            settle("No callers of $id") { true }
            service.showCallees(id, nowhere)
            settle("Nothing called by $id") { true }
        }
        assertTrue(drawn().size > first.size)
        first.forEach { (file, only) -> assertEquals(file, only, drawn()[file]) }
    }

    fun `test deleted methods share a row that opens, also when one of them is looked for`() {
        val service = DiffMapService.of(project)
        val window = Window()
        ProjectLevelVcsManager.getInstance(project).setDirectoryMappings(listOf(VcsDirectoryMapping(root.path, "Git")))
        background { GitRepositoryManager.getInstance(project).updateAllRepositories() }
        fun settle(what: String, done: () -> Boolean) = PlatformTestUtil.waitWithEventsDispatching(what, { !service.busy && done() }, 30)
        val document = FileDocumentManager.getInstance().getDocument(file("src/main/java/shop/order/repository/JdbcOrderRepository.java"))!!
        WriteCommandAction.runWriteCommandAction(project) { document.setText("package shop.order.repository;\n\nclass JdbcOrderRepository {\n}\n") }
        service.attach(window)
        settle("No map") { service.model?.flowsSearched == true }

        val cls = "shop.order.repository.JdbcOrderRepository"
        val gone = service.model!!.members.filter { it.classId == cls && it.status == Status.DELETED && it.kind == MemberKind.METHOD }.map { it.id }
        assertEquals(2, gone.size)
        val row = deletedRow(cls)
        assertTrue(row in window.members && gone.none { it in window.members })
        assertTrue("Folded, they are still there to review", service.progress.total >= 2 && service.reviewables.containsAll(gone))
        service.openMenu(row, RelativePoint(JLabel(), Point(0, 0))) // It has none, and must not fail.

        service.toggle(row)
        assertTrue(window.members.containsAll(gone + row))
        service.toggle(row)
        assertTrue(gone.none { it in window.members })
        service.reveal(gone.first())
        assertTrue(window.members.containsAll(gone))
        assertEquals(gone.first(), window.selected)
        service.refresh()
        settle("Not refreshed") { !service.stale }
        assertTrue("A refresh keeps the row open", window.members.containsAll(gone))
    }

    fun `test unchanged methods share a row that search opens and a refresh keeps`() {
        val service = DiffMapService.of(project)
        val window = Window()
        ProjectLevelVcsManager.getInstance(project).setDirectoryMappings(listOf(VcsDirectoryMapping(root.path, "Git")))
        background { GitRepositoryManager.getInstance(project).updateAllRepositories() }
        fun settle(what: String, done: () -> Boolean) = PlatformTestUtil.waitWithEventsDispatching(what, { !service.busy && done() }, 30)
        fun git(vararg arguments: String) = assertEquals(
            0, ProcessBuilder(listOf("git", "-c", "user.name=Test", "-c", "user.email=test@example.com") + arguments).directory(File(root.path)).start().waitFor(),
        )
        val names = (1..5).map { "helper$it" }
        // Written outside the IDE, which would otherwise ask whether to add them to Git.
        fun write(name: String, text: String) = File(root.path, "src/main/java/shop/order/repository/$name").writeText("package shop.order.repository;\n\n$text\n")
        write("Helpers.java", "class Helpers {\n" + names.joinToString("") { "    static void $it() {}\n" } + "}")
        git("add", "src/main/java/shop/order/repository/Helpers.java")
        git("commit", "-q", "-m", "Helpers", "--", "src/main/java/shop/order/repository/Helpers.java")
        write("Caller.java", "class Caller {\n    void all() {\n" + names.joinToString("") { "        Helpers.$it();\n" } + "    }\n}")
        VfsUtil.markDirtyAndRefresh(false, true, true, root)
        service.attach(window)
        settle("No map") { service.model?.flowsSearched == true }

        val row = unchangedRow("shop.order.repository.Helpers")
        val ids = names.map { "shop.order.repository.Helpers#$it()" }
        assertTrue("${window.members}", row in window.members && ids.none { it in window.members })
        val arrow = window.picture!!.edges.single { it.to == row }
        assertEquals(5, arrow.count)
        val before = service.model!!.edges.toSet()
        service.toggle(row)
        assertTrue(window.members.containsAll(ids))
        service.toggle(row)
        assertTrue(ids.none { it in window.members })
        assertEquals("Nothing about the analysis changes", before, service.model!!.edges.toSet())
        service.reveal(ids[2])
        assertTrue(window.members.containsAll(ids))
        assertEquals(ids[2], window.selected)
        service.refresh()
        settle("Not refreshed") { !service.stale }
        assertTrue("A refresh keeps the row open", window.members.containsAll(ids))
        service.toggle(row)

        // A method that someone extends from is one they asked for, and so is what that adds.
        service.showCallers(ids[0], nowhere)
        settle("The step does not end") { ids[0] in window.members }
        assertEquals("Four are left in the row", 4, service.rowOf(row)!!.label.substringBefore(' ').toInt())
    }

    fun `test going back warns only when the code changed since that map was read`() {
        val service = DiffMapService.of(project)
        val window = Window()
        ProjectLevelVcsManager.getInstance(project).setDirectoryMappings(listOf(VcsDirectoryMapping(root.path, "Git")))
        background { GitRepositoryManager.getInstance(project).updateAllRepositories() }
        fun settle(what: String, done: () -> Boolean) = PlatformTestUtil.waitWithEventsDispatching(what, { !service.busy && done() }, 30)
        fun openFrom(id: String) {
            service.startFrom(id)
            settle("No map from $id") { window.start == id }
        }
        val pay = "shop.payment.CardPayment#pay(long)"
        val placeOrder = "shop.order.service.OrderService#placeOrder(OrderRequest)"

        service.attach(window)
        settle("No map of the changes") { window.start == null && window.methods.size == 16 }
        assertFalse("Finding the repository is no change", service.stale)

        // A commit moves what counts as a change, but not the code a map from a method shows.
        openFrom(pay)
        openFrom(placeOrder)
        var noticed = false
        project.messageBus.connect(testRootDisposable).subscribe(GitRepository.GIT_REPO_CHANGE, GitRepositoryChangeListener { noticed = true })
        val commit = ProcessBuilder("git", "-c", "user.name=Test", "-c", "user.email=test@example.com", "commit", "-qm", "Outside")
            .directory(File(root.path)).start()
        assertEquals(0, commit.waitFor())
        VfsUtil.markDirtyAndRefresh(false, true, true, root.findChild(".git"))
        PlatformTestUtil.waitWithEventsDispatching("The commit was not noticed", { noticed }, 10)
        PlatformTestUtil.dispatchAllEventsInIdeEventQueue()
        assertFalse("The map from a method is still right", service.stale)
        service.back()
        assertEquals(pay, window.start)
        assertFalse("So is the one before it", service.stale)
        service.back()
        assertNull(window.start)
        assertTrue("The map of changes is not", service.stale)
        service.refresh()
        settle("Not refreshed after the commit") { !service.stale && window.methods.size < 16 }

        // Two edits, and the first one already put the later map out of date.
        openFrom(pay)
        val document = FileDocumentManager.getInstance().getDocument(file("src/main/java/shop/payment/PaymentClient.java"))!!
        fun edit() = WriteCommandAction.runWriteCommandAction(project) { document.insertString(0, "// edited\n") }
        edit()
        assertTrue(service.stale)
        openFrom(placeOrder)
        assertFalse("Read after the edit, which was saved first", service.stale)
        edit()
        edit()
        service.back()
        assertEquals(pay, window.start)
        assertTrue("The code changed while the later map was open", service.stale)
        service.back()
        assertNull(window.start)
        assertTrue(service.stale)
        service.refresh()
        // The files are saved just before the code is read, so from then on an edit can be missed.
        PlatformTestUtil.waitWithEventsDispatching("Not saved", { !FileDocumentManager.getInstance().isDocumentUnsaved(document) }, 10)
        edit()
        settle("Not refreshed") { true }
        assertTrue("An edit during a refresh is not lost", service.stale)
        service.refresh()
        settle("Not refreshed again") { !service.stale }
    }

    fun `test ticks follow the code from uncommitted to staged to committed, and an edit clears only its own`() {
        val service = DiffMapService.of(project)
        val window = Window()
        ProjectLevelVcsManager.getInstance(project).setDirectoryMappings(listOf(VcsDirectoryMapping(root.path, "Git")))
        background { GitRepositoryManager.getInstance(project).updateAllRepositories() }
        fun settle(what: String, done: () -> Boolean) = PlatformTestUtil.waitWithEventsDispatching(what, { !service.busy && done() }, 30)
        fun git(vararg arguments: String) = assertEquals(
            0, ProcessBuilder(listOf("git", "-c", "user.name=Test", "-c", "user.email=test@example.com") + arguments).directory(File(root.path)).start().waitFor(),
        )
        service.attach(window)
        settle("No map") { window.methods.size == 16 && service.model!!.flowsSearched }
        val total = service.progress.total
        assertEquals(0, service.progress.done)
        // The nine changed members in uncommitted.json. No class declaration changed.
        assertEquals(9, total)
        assertFalse(service.hasChangedSince)

        // Everything is ticked while it is uncommitted.
        val all = reviewablesOf(service.model!!).map { it.id }
        all.forEach(service::toggleReviewed)
        assertEquals(total, service.progress.done)
        assertEquals(0, service.progress.lookHardLeft)
        assertEmpty(window.reviewed.filterValues { it == false }.keys)
        assertNull("An unchanged method is not reviewed", window.reviewed["shop.payment.CardPayment#pay(long)"])

        // A restart: what is saved is read into a new state.
        val state = ReviewState.of(project)
        val saved = serialize(state.state)!!
        state.loadState(ReviewState.Values())
        service.refresh()
        settle("Not forgotten") { service.progress.done == 0 && service.model!!.flowsSearched }
        state.loadState(saved.deserialize(ReviewState.Values::class.java))

        git("add", "-A")
        service.mapChanges(Scope.Staged)
        settle("No staged map") { service.start == Start.Changes(Scope.Staged) && service.progress.total > 0 && service.model!!.flowsSearched }
        assertEquals("Staging keeps every tick", total to total, service.progress.run { done to this.total })

        git("commit", "-qm", "Reviewed")
        service.mapChanges(Scope.Branch())
        settle("No branch map") { service.start == Start.Changes(Scope.Branch()) && service.progress.total > 0 && service.model!!.flowsSearched }
        val branch = service.model!!
        // What was committed before the review is on this map too, and was never ticked.
        val unticked = reviewablesOf(branch).map { it.id }.filter { service.reviewed(it) == false }
        assertTrue(unticked.toString(), unticked.none { it in all && branch.members.any { m -> m.id == it && m.status != Status.DELETED } })
        unticked.forEach(service::toggleReviewed)
        assertEquals(service.progress.total, service.progress.done)

        // A later edit to one method.
        val cancel = "shop.order.service.OrderService#cancel(long)"
        val file = file("src/main/java/shop/order/service/OrderService.java")
        val document = FileDocumentManager.getInstance().getDocument(file)!!
        val at = document.text.indexOf('{', document.text.indexOf("cancel(long")) + 1
        WriteCommandAction.runWriteCommandAction(project) { document.insertString(at, " int extra = 1; ") }
        service.refresh()
        settle("The edit is not on the map: ${service.progress}") { service.model!!.flowsSearched && service.progress.run { done < this.total } }
        assertEquals(listOf(cancel), reviewablesOf(service.model!!).map { it.id }.filter { service.reviewed(it) == false })
        assertEquals(setOf(cancel), window.reviewed.filterValues { it == false }.keys)

        val methods = window.methods
        assertTrue(service.hasChangedSince)
        service.showSinceLastReview(true)
        assertTrue(cancel in window.methods)
        assertTrue("Only that and what is around it", window.methods.size < methods.size)
        assertTrue(service.projection!!.summary, "before your last review off" in service.projection!!.summary)
        service.nextToReview()
        assertEquals(cancel, window.selected)
        service.toggleReviewed(cancel)
        assertTrue("It does not vanish while it is being ticked", cancel in window.methods)
        service.refresh()
        settle("Not everything is shown again") { service.options.since == null && window.methods.size == methods.size }

        // A map from the caret has nothing to tick.
        service.startFrom(cancel)
        settle("No map from the method") { window.start == cancel }
        assertEquals(0, service.progress.total)
        assertNull(window.reviewed[cancel])
    }

    fun `test explanations need consent, and another tool changes nothing else`() {
        val service = DiffMapService.of(project)
        val window = Window()
        val settings = ExplainSettings.get()
        Disposer.register(testRootDisposable) { settings.turnOff(project) }
        ProjectLevelVcsManager.getInstance(project).setDirectoryMappings(listOf(VcsDirectoryMapping(root.path, "Git")))
        background { GitRepositoryManager.getInstance(project).updateAllRepositories() }
        fun settle(what: String, done: () -> Boolean) =
            PlatformTestUtil.waitWithEventsDispatching(what, { !service.busy && !service.explainingNow && done() }, 30)

        // With no tool chosen the map is complete, and no question is asked.
        service.connect = { null }
        service.confirm = { _, _ -> throw AssertionError("Nothing to ask") }
        service.forgetExplanations()
        service.attach(window)
        settle("No map") { window.methods.size == 16 && service.model!!.flowsSearched }
        assertFalse(service.explanationsOn)
        assertEmpty(window.explained.values)

        val sent = mutableListOf<String>()
        val told = mutableListOf<Pair<String, String>>()
        service.notify = { title, text -> told += title to text }
        var fake = FakeProvider("good", sent)
        service.connect = { Connection(fake, Tool("fake")) }
        val arrows = window.arrows
        val methods = service.unexplained.methods.map { it.id }.toSet()
        val connections = service.unexplained.connections.map { "${it.from} -> ${it.to}" }.toSet()
        assertTrue("Unchanged methods in view count too", "shop.payment.CardPayment#pay(long)" in methods)
        assertTrue(connections.toString(), "shop.order.controller.OrderController#cancel(long) -> shop.order.service.OrderService#cancel(long)" in connections)
        assertFalse("Nobody wrote this call", "shop.order.repository.OrderRepository#save(Order) -> shop.order.repository.JdbcOrderRepository#save(Order)" in connections)
        assertTrue("Every connection is an arrow", window.arrows.containsAll(connections))

        val previews = mutableListOf<Preview>()
        service.confirm = { preview, first -> assertTrue(first); previews += preview; false }
        service.explainView()
        settle("Not asked") { previews.size == 1 }
        assertEmpty("Nothing is sent without consent", sent)
        assertEmpty("Saying no needs no notification", told)
        assertFalse(service.explanationsOn)

        // One click explains the view, and then there is nothing left to explain in it.
        service.confirm = { preview, _ -> previews += preview; true }
        service.explainView()
        settle("The view is not explained") { service.unexplained.isEmpty }
        assertEquals(previews.last().prompts, sent)
        assertEquals(methods, window.explained.keys)
        assertEquals(connections, window.explainedArrows)
        assertEquals("AI explanation", window.explained.values.first().title)
        assertEquals(arrows, window.arrows)
        assertEquals("Explanations are ready", told.single().first)
        assertTrue(told.single().second, told.single().second.startsWith("Explained ${methods.size} methods, ${connections.size} connections."))
        val before = sent.size
        service.explainView()
        assertFalse(service.explainingNow)
        assertEquals(before, sent.size)

        // A flow is another view. Another tool: its own consent, the same map, prompts and checks. It also makes an id up.
        fake = FakeProvider("invented", sent)
        service.connect = { Connection(object : ExplanationProvider by fake { override val id = "other" }, Tool("other")) }
        val post = service.model!!.flows.single { it.label == "POST /orders" }
        service.chooseFlow(post.id)
        settle("The flow is not shown") { post.steps.first() in window.methods }
        assertEquals(post, service.unexplained.flow)
        assertTrue(service.unexplained.methods.all { it.id in post.steps })
        val drawn = window.arrows
        service.explainView()
        settle("The flow is not explained") { service.unexplained.isEmpty }
        assertEquals("The other tool was asked about too", 3, previews.size)
        assertEquals("Explains ${post.id}.", window.flowText)
        assertNull(service.explainNote)
        assertTrue(told.last().second, "the flow POST /orders" in told.last().second && "ignored" in told.last().second)
        assertFalse(window.explained.keys.any { "Made" in it })
        assertEquals(drawn, window.arrows)
        assertTrue(sent.last { "### Flow" in it }.contains("Steps in order: OrderController.create()"))

        // Changing the code puts the text out of date, and the view can be explained again.
        val file = file("src/main/java/shop/order/service/OrderService.java")
        val changed = "shop.order.service.OrderService#placeOrder(OrderRequest)"
        assertFalse(changed in window.outOfDate)
        WriteCommandAction.runWriteCommandAction(project) {
            val document = FileDocumentManager.getInstance().getDocument(file)!!
            document.insertString(document.text.indexOf("reserve(line)"), "/* later */ ")
        }
        service.refresh()
        settle("Not out of date") { changed in window.outOfDate && !service.unexplained.isEmpty }
        val old = sent.size
        WriteCommandAction.runWriteCommandAction(project) {
            val document = FileDocumentManager.getInstance().getDocument(file)!!
            document.insertString(document.text.indexOf("reserve(line)"), "/* later still */ ")
        }
        service.explainView()
        settle("Code that is not on the map must not be sent") { service.explainNote != null }
        assertEquals(old, sent.size)
        assertEquals("With the window closed, a failure is told too", "The code was not explained", told.last().first)

        // What may not be sent is counted, and does not keep the button on.
        service.refresh()
        settle("Not refreshed") { !service.stale && !service.unexplained.isEmpty }
        ExplainSettings.get().state.excludes = "OrderService.java"
        try {
            service.explainView()
            settle("Excluded code is not counted") { service.unexplained.isEmpty }
            assertTrue(told.last().second, "left out" in told.last().second)
            assertTrue(service.unexplained.leftOut > 0)
            assertFalse(sent.drop(old).any { "later" in it })
        } finally {
            ExplainSettings.get().state.excludes = ""
        }

        // The task goes the same way, but is shown every time, and covers the change and nothing else.
        val earlier = sent.size
        val asks = mutableListOf<Preview>()
        service.askTask = { _, _ -> "Let customers cancel" }
        service.confirm = { preview, first -> assertFalse(first); asks += preview; false }
        service.compareWithTask()
        settle("Not asked about the task") { asks.size == 1 }
        assertEquals("Nothing is sent without a yes", earlier, sent.size)
        service.confirm = { preview, _ -> asks += preview; true }
        service.compareWithTask()
        settle("Not compared") { service.taskResult != null }
        assertEquals(asks.last().prompts, sent.drop(earlier))
        val result = service.taskResult!!
        assertEquals("Let customers cancel", result.compared.askedNotFound.single().quote)
        assertEquals(reviewablesOf(service.model!!).map { it.id }.toSet(), result.compared.foundNotAsked.map { it.id }.toSet())
        assertFalse("Unchanged files are not sent", "CardPayment.java" in sent.last())
        assertTrue("What was deleted is", "-class LegacyExport" in sent.last())
        assertTrue(told.last().second, "${service.progress.total} found, not asked for" in told.last().second)
        assertFalse(service.isOutOfDate(result))

        service.turnExplanationsOff()
        assertEmpty(window.explained.values)
        assertFalse(service.explanationsOn)
    }

    fun `test the summary covers the whole change of each scope, and is kept`() {
        val service = DiffMapService.of(project)
        val window = Window()
        val settings = ExplainSettings.get()
        Disposer.register(testRootDisposable) { settings.loadState(ExplainSettings.Values()) }
        ProjectLevelVcsManager.getInstance(project).setDirectoryMappings(listOf(VcsDirectoryMapping(root.path, "Git")))
        background { GitRepositoryManager.getInstance(project).updateAllRepositories() }
        fun settle(what: String, done: () -> Boolean) =
            PlatformTestUtil.waitWithEventsDispatching(what, { !service.busy && !service.explainingNow && done() }, 30)
        fun git(vararg arguments: String) = ProcessBuilder(listOf("git") + arguments).directory(File(root.path)).start().inputStream.bufferedReader().readText()
        val sent = mutableListOf<String>()
        val previews = mutableListOf<Preview>()
        val told = mutableListOf<Pair<String, String>>()
        val shown = mutableListOf<SummaryView>()
        service.connect = { Connection(FakeProvider("invented", sent), Tool("fake")) }
        service.confirm = { preview, _ -> previews += preview; false }
        service.notify = { title, text -> told += title to text }
        service.showSummary = { shown += it }
        service.forgetExplanations()
        assertEquals("There is no map to explain", service.whyNotSummary())
        service.attach(window)
        settle("No map") { window.methods.size == 16 && service.model!!.flowsSearched }

        // Nothing goes without a yes, and that is asked every time.
        assertNull(service.summary())
        assertNull(service.whyNotSummary())
        service.openSummary()
        settle("Not asked") { previews.size == 1 }
        assertEmpty(sent)
        assertNull(service.summary())
        service.confirm = { preview, _ -> previews += preview; true }
        service.openSummary()
        settle("Not summarised") { service.summary() != null }
        assertEquals(previews.last().prompts, sent)
        assertFalse("Only a branch has commits of its own", "Commit messages, oldest" in sent.single())
        val made = service.summary()!!
        assertFalse(made.outOfDate)
        assertEquals(reviewablesOf(service.model!!).map { it.id }.toSet(), made.summary.items.single().ids.toSet())
        assertTrue(made.summary.notSeen!!, "1 answer about code that is not in the change" in made.summary.notSeen!!)
        assertEquals("The summary is ready" to made.summary.overview, told.last())

        // The kept one is shown without asking again.
        service.openSummary()
        assertFalse(service.explainingNow)
        assertSame(made.summary, shown.single().summary)
        assertEquals(1, sent.size)

        // Each choice of changes has its own. A branch also sends what its commits say, and never who made them.
        service.mapChanges(Scope.Branch())
        settle("No branch map") { service.base != null && service.model!!.flowsSearched }
        assertNull(service.summary())
        service.openSummary()
        settle("The branch is not summarised") { service.summary() != null }
        val subjects = git("log", "--reverse", "--format=%s", "${service.base}..HEAD").lines().filter { it.isNotBlank() }
        assertFalse(subjects.isEmpty())
        for (subject in subjects) assertTrue(sent.last(), "- $subject" in sent.last().lines())
        for (author in git("log", "--format=%an%n%ae").lines().filter { it.isNotBlank() }.toSet()) assertFalse(author, author in sent.last())
        service.mapChanges(Scope.Uncommitted)
        settle("Not back") { service.base == null && service.model!!.flowsSearched }
        assertSame(made.summary, service.summary()!!.summary)

        // An edit puts it out of date. It can still be read, and made again after a refresh.
        val file = file("src/main/java/shop/order/service/OrderService.java")
        WriteCommandAction.runWriteCommandAction(project) {
            val document = FileDocumentManager.getInstance().getDocument(file)!!
            document.insertString(document.text.indexOf("reserve(line)"), "/* later */ ")
        }
        assertTrue(service.summary()!!.outOfDate)
        assertEquals("The code has changed. Refresh the map first", service.whyNotSummary())
        service.summarise()
        assertFalse(service.explainingNow)
        service.refresh()
        settle("Not refreshed") { !service.stale && service.model!!.flowsSearched }
        assertTrue(service.summary()!!.outOfDate)
        service.summarise()
        settle("Not made again") { service.summary()?.outOfDate == false }
        assertTrue("later" in sent.last())

        // Turning explanations off hides it, and forgetting them deletes it.
        service.turnExplanationsOff()
        assertNull(service.summary())
        settings.consentOf(project).give(service.connect()!!)
        assertNotNull(service.summary())
        service.forgetExplanations()
        PlatformTestUtil.waitWithEventsDispatching("Not forgotten", { service.summary() == null }, 30)
    }

    fun `test code opened from the map has its line coloured`() {
        val service = DiffMapService.of(project)
        val window = Window()
        ProjectLevelVcsManager.getInstance(project).setDirectoryMappings(listOf(VcsDirectoryMapping(root.path, "Git")))
        background { GitRepositoryManager.getInstance(project).updateAllRepositories() }
        service.attach(window)
        PlatformTestUtil.waitWithEventsDispatching("No map", { !service.busy && window.methods.size == 16 && service.model!!.flowsSearched }, 30)
        fun lines() = FileEditorManager.getInstance(project).allEditors.filterIsInstance<TextEditor>().map { it.editor }.flatMap { editor ->
            editor.markupModel.allHighlighters.filter { it.layer == HighlighterLayer.SELECTION - 1 }
                .map { mark -> editor.document.run { getLineNumber(mark.startOffset).let { getText(TextRange(getLineStartOffset(it), getLineEndOffset(it))) } }.trim() }
        }
        service.open("shop.order.service.OrderService#cancel(long)", focus = false)
        PlatformTestUtil.waitWithEventsDispatching("The method is not coloured", { lines() == listOf("public void cancel(long id) {") }, 30)

        // An arrow goes to the call, in another file, and takes the colour with it.
        val call = service.projection!!.arrows.entries.single { (_, calls) ->
            calls.any { it.from == "shop.order.controller.OrderController#cancel(long)" && it.to == "shop.order.service.OrderService#cancel(long)" }
        }
        service.openArrow(call.key, RelativePoint(JPanel(), Point()))
        PlatformTestUtil.waitWithEventsDispatching("The call is not coloured: ${lines()}", { lines().singleOrNull()?.contains(".cancel(id)") == true }, 30)
    }

    fun `test code opens in the diff when that is chosen`() {
        val service = DiffMapService.of(project)
        val window = Window()
        Disposer.register(testRootDisposable) { service.opensInDiff = false }
        ProjectLevelVcsManager.getInstance(project).setDirectoryMappings(listOf(VcsDirectoryMapping(root.path, "Git")))
        background { GitRepositoryManager.getInstance(project).updateAllRepositories() }
        service.attach(window)
        fun settle(scope: Scope) = PlatformTestUtil.waitWithEventsDispatching("No map", { !service.busy && (service.start as Start.Changes).scope == scope && service.model?.flowsSearched == true }, 30)
        settle(Scope.Uncommitted)
        val shown = mutableListOf<SimpleDiffRequest>()
        service.showDiff = { shown += it }
        val files = FileEditorManager.getInstance(project)
        /** The line a diff goes to, with its side. */
        fun line(request: SimpleDiffRequest) = request.getUserData(DiffUserDataKeys.SCROLL_TO_LINE)!!.let { at ->
            at.first to (at.first.select(request.contents) as DocumentContent).document.text.lines()[at.second].trim()
        }
        fun next(what: () -> Unit): SimpleDiffRequest {
            val before = shown.size
            what()
            PlatformTestUtil.waitWithEventsDispatching("No diff", { shown.size == before + 1 }, 30)
            return shown.last()
        }
        val cancel = "shop.order.service.OrderService#cancel(long)"
        val unchanged = "shop.payment.CardPayment#pay(long)"
        assertFalse("Off until it is chosen", service.opensInDiff)
        service.open(cancel, focus = false)
        PlatformTestUtil.waitWithEventsDispatching("Not opened", { files.openFiles.any { it.name == "OrderService.java" } }, 30)
        assertEmpty(shown)

        service.opensInDiff = true
        assertEquals(Side.RIGHT to "public void cancel(long id) {", line(next { service.open(cancel, focus = false) }))
        // An arrow goes to the line of the call.
        val call = service.projection!!.arrows.entries.single { (_, calls) -> calls.any { it.from == "shop.order.controller.OrderController#cancel(long)" && it.to == cancel } }
        assertTrue(line(next { service.openArrow(call.key, RelativePoint(JPanel(), Point())) }).second.contains(".cancel(id)"))
        // The colour is put on the editor that the IDE makes for that side.
        val request = next { service.open(cancel, focus = false) }
        val document = (request.contents[1] as DocumentContent).document
        val editor = EditorFactory.getInstance().createEditor(document, project, EditorKind.DIFF)
        try {
            assertEquals(listOf("public void cancel(long id) {"), editor.markupModel.allHighlighters.map { document.text.lines()[document.getLineNumber(it.startOffset)].trim() })
        } finally {
            EditorFactory.getInstance().releaseEditor(editor)
        }

        // What did not change has no diff, and the menu can still open the file.
        val count = shown.size
        service.open(unchanged, focus = false)
        PlatformTestUtil.waitWithEventsDispatching("Not opened as a file", { files.openFiles.any { it.name == "CardPayment.java" } }, 30)
        files.openFiles.forEach(files::closeFile)
        service.openCode(cancel, focus = false)
        PlatformTestUtil.waitWithEventsDispatching("Not opened as a file", { files.openFiles.any { it.name == "OrderService.java" } }, 30)
        assertEquals(count, shown.size)

        // The staged version has other line numbers than the file. A branch has a diff too.
        service.mapChanges(Scope.Staged)
        settle(Scope.Staged)
        val staged = next { service.open(cancel, focus = false) }
        assertEquals("Staged", staged.contentTitles[1])
        assertEquals(Side.RIGHT to "public void cancel(long id) {", line(staged))
        service.mapChanges(Scope.Branch())
        settle(Scope.Branch())
        assertTrue(next { service.open(cancel, focus = false) }.contentTitles[0].startsWith("Where the branch split"))
    }

    fun `test what starts by itself needs its own consent, and only asks for what is missing`() {
        val service = DiffMapService.of(project)
        val window = Window()
        val settings = ExplainSettings.get()
        Disposer.register(testRootDisposable) { settings.loadState(ExplainSettings.Values()) }
        ProjectLevelVcsManager.getInstance(project).setDirectoryMappings(listOf(VcsDirectoryMapping(root.path, "Git")))
        background { GitRepositoryManager.getInstance(project).updateAllRepositories() }
        fun settle(what: String, done: () -> Boolean) =
            PlatformTestUtil.waitWithEventsDispatching(what, { !service.busy && !service.explainingNow && done() }, 30)
        fun refresh() {
            service.refresh()
            settle("Not refreshed") { !service.stale && service.model!!.flowsSearched }
            // What starts by itself comes just after the map.
            repeat(5) { PlatformTestUtil.dispatchAllEventsInIdeEventQueue(); Thread.sleep(50) }
            settle("Still at work") { true }
        }
        val sent = mutableListOf<String>()
        val told = mutableListOf<Pair<String, String>>()
        val connection = Connection(FakeProvider("good", sent), Tool("fake"))
        service.connect = { connection }
        service.confirm = { _, _ -> throw AssertionError("This is not what is asked") }
        service.confirmAutomatic = { _, _ -> throw AssertionError("Only a click on the bar shows a preview") }
        service.showSummary = { throw AssertionError("No window opens by itself") }
        service.notify = { title, text -> told += title to text }
        service.forgetExplanations()
        service.attach(window)
        settle("No map") { window.methods.size == 16 && service.model!!.flowsSearched }
        refresh()
        assertNull("Off until it is switched on", service.automaticQuestion)

        // What was allowed for explanations the developer asks for is not enough.
        settings.consentOf(project).give(connection)
        settings.state.autoSummary = true
        settings.state.autoMethods = true
        refresh()
        assertEquals("Let Fake summarise changes and explain changed methods automatically?", service.automaticQuestion)
        assertEmpty(sent)

        val previews = mutableListOf<Preview>()
        service.confirmAutomatic = { preview, kinds -> assertEquals(Automatic.entries.toSet(), kinds); previews += preview; false }
        service.agreeToAutomatic()
        settle("Not asked") { previews.size == 1 }
        assertEmpty("Nothing is sent without a yes", sent)
        assertNotNull(service.automaticQuestion)
        assertFalse(service.isAutomatic)

        service.confirmAutomatic = { preview, _ -> previews += preview; true }
        service.agreeToAutomatic()
        settle("Not started") { service.summary() != null && window.explained.isNotEmpty() }
        assertEquals("Exactly what was shown", previews.last().prompts, sent)
        assertNull(service.automaticQuestion)
        assertTrue(service.isAutomatic)
        val changed = service.model!!.members.filter { it.status != Status.EXISTING && it.status != Status.DELETED }.map { it.id }.toSet()
        assertTrue("Only changed methods", changed.containsAll(window.explained.keys))
        assertEmpty(window.explainedArrows)
        assertEquals(listOf("The summary is ready", "Explanations are ready"), told.map { it.first })

        // Nothing is missing now, also not after an edit. That only puts things out of date.
        val before = sent.size
        refresh()
        assertEquals(before, sent.size)
        val file = file("src/main/java/shop/order/service/OrderService.java")
        fun edit(at: String) = WriteCommandAction.runWriteCommandAction(project) {
            val document = FileDocumentManager.getInstance().getDocument(file)!!
            document.insertString(document.text.indexOf(at), "/* later */ ")
        }
        edit("throw new IllegalArgumentException")
        refresh()
        assertTrue(service.summary()!!.outOfDate)
        assertEquals(setOf("shop.order.service.OrderService#validate(OrderRequest)"), window.outOfDate)
        assertEquals(before, sent.size)

        // A method that was not part of the change before has no explanation yet.
        edit("reserve(line)")
        refresh()
        assertEquals(before + 1, sent.size)
        assertEquals(listOf("shop.order.service.OrderService#placeOrder(OrderRequest)"), Regex("^### Method: (.+)$", RegexOption.MULTILINE).findAll(sent.last()).map { it.groupValues[1] }.toList())

        // Another choice of changes has no summary yet, and needs no other question.
        service.mapChanges(Scope.Staged)
        settle("The staged changes are not summarised") { (service.start as Start.Changes).scope == Scope.Staged && service.summary() != null }
        assertTrue(sent.size > before)

        // The limit counts what is explained already, so refreshing does not go past it.
        service.mapChanges(Scope.Uncommitted)
        settle("Not back") { (service.start as Start.Changes).scope == Scope.Uncommitted && service.model!!.flowsSearched }
        service.forgetExplanations()
        PlatformTestUtil.waitWithEventsDispatching("Not forgotten", { service.summary() == null }, 30)
        service.automaticLimit = 2
        refresh()
        settle("Not explained up to the limit") { window.explained.size == 2 }
        assertTrue(told.last().second, "more changed methods in view left for you" in told.last().second)
        val limited = sent.size
        refresh()
        assertEquals(limited, sent.size)
        assertEquals(2, window.explained.size)
        service.automaticLimit = 25

        // A map that is opened while the tool is at work gets its turn afterwards.
        service.forgetExplanations()
        PlatformTestUtil.waitWithEventsDispatching("Not forgotten", { service.summary() == null }, 30)
        val gate = CompletableDeferred<Unit>()
        var waiting = false
        val fake = connection.provider
        service.connect = { Connection(object : ExplanationProvider by fake {
            override suspend fun ask(tool: Tool, prompt: String, schema: String): String {
                waiting = true
                gate.await()
                return fake.ask(tool, prompt, schema)
            }
        }, connection.tool) }
        service.refresh()
        PlatformTestUtil.waitWithEventsDispatching("Not started", { waiting && !service.busy }, 30)
        service.mapChanges(Scope.Staged)
        PlatformTestUtil.waitWithEventsDispatching("No staged map", { !service.busy && service.model!!.flowsSearched }, 30)
        repeat(5) { PlatformTestUtil.dispatchAllEventsInIdeEventQueue(); Thread.sleep(50) }
        assertNull(service.summary())
        gate.complete(Unit)
        settle("The staged changes had no turn") { service.summary() != null }
        service.connect = { connection }
        service.mapChanges(Scope.Uncommitted)
        settle("Not back") { (service.start as Start.Changes).scope == Scope.Uncommitted && service.model!!.flowsSearched }
        assertNotNull("The first map got its summary too", service.summary())

        // With everything shown first, nothing starts by itself.
        service.forgetExplanations()
        PlatformTestUtil.waitWithEventsDispatching("Not forgotten", { service.summary() == null }, 30)
        val quiet = sent.size
        settings.state.alwaysShow = true
        refresh()
        assertEquals(quiet, sent.size)
        settings.state.alwaysShow = false

        // After Stop, these changes are left alone.
        val slow = FakeProvider("slow", mutableListOf())
        service.connect = { Connection(slow, Tool("fake")) }
        service.refresh()
        PlatformTestUtil.waitWithEventsDispatching("Not started", { slow.running }, 30)
        service.stopExplaining()
        settle("Not stopped") { service.working == null }
        service.connect = { connection }
        refresh()
        assertEquals(quiet, sent.size)

        // Taken back, it is not asked again either, and what the developer asks for still works.
        service.mapChanges(Scope.Branch())
        settle("The branch is not summarised") { service.base != null && service.summary() != null }
        service.stopAutomatic()
        assertFalse(service.isAutomatic)
        service.forgetExplanations()
        PlatformTestUtil.waitWithEventsDispatching("Not forgotten", { service.summary() == null }, 30)
        val last = sent.size
        refresh()
        assertNull(service.automaticQuestion)
        assertEquals(last, sent.size)
        assertTrue(settings.consentOf(project).givenTo(connection))
    }

    fun `test the bulb offers the view, and the menu one method`() {
        val service = DiffMapService.of(project)
        val window = Window()
        val settings = ExplainSettings.get()
        Disposer.register(testRootDisposable) { settings.loadState(ExplainSettings.Values()) }
        ProjectLevelVcsManager.getInstance(project).setDirectoryMappings(listOf(VcsDirectoryMapping(root.path, "Git")))
        background { GitRepositoryManager.getInstance(project).updateAllRepositories() }
        fun settle(what: String, done: () -> Boolean) =
            PlatformTestUtil.waitWithEventsDispatching(what, { !service.busy && !service.explainingNow && done() }, 30)
        fun items(id: String? = null) = explainItems(service, id).map { it.templatePresentation.text }

        val sent = mutableListOf<String>()
        var asked = 0
        service.connect = { Connection(FakeProvider("good", sent), Tool("fake")) }
        service.confirm = { _, _ -> asked++; true }
        service.notify = { _, _ -> }
        service.forgetExplanations()
        assertNull("No map", service.offer)
        service.attach(window)
        settle("No map") { window.methods.size == 16 && service.model!!.flowsSearched }

        // The bulb is on what would be sent, and says how much that is. Nothing was sent or asked for it.
        val all = service.unexplained
        assertEquals(all.methods.map { it.id }.toSet(), service.offer!!.ids)
        assertEquals("Explain ${all.methods.size} methods, ${all.connections.size} connections in view", service.offer!!.text)
        assertTrue(window.methods.containsAll(service.offer!!.ids))
        val deleted = service.model!!.members.filter { it.status == Status.DELETED }.map { it.id }
        assertFalse(deleted.isEmpty())
        assertTrue(service.offer!!.ids.none { it in deleted })
        assertEmpty(sent)
        assertEquals(0, asked)

        // One method, without the calls around it.
        val one = "shop.order.service.OrderService#cancel(long)"
        assertEquals(listOf("Explain Only This Method", service.offer!!.text), items(one))
        assertEquals("On a class or the map there is only the view", listOf(service.offer!!.text), items())
        assertNull(service.whyNotMethod(one))
        service.explainOnly(one)
        settle("The method is not explained") { window.explained.isNotEmpty() }
        assertEquals(setOf(one), window.explained.keys)
        assertEmpty(window.explainedArrows)
        assertEquals(1, asked)
        assertEquals(listOf(one), Regex("^### (?:Method|Connection|Flow): (.+)$", RegexOption.MULTILINE).findAll(sent.single()).map { it.groupValues[1] }.toList())
        assertFalse(one in service.offer!!.ids)
        assertEquals(all.methods.size - 1, service.offer!!.ids.size)
        assertEquals("This method is explained", service.whyNotMethod(one))
        service.explainOnly(one)
        assertFalse(service.explainingNow)

        // Stop ends it, and the bulb comes back.
        val slow = FakeProvider("slow", mutableListOf())
        service.connect = { Connection(slow, Tool("fake")) }
        val left = service.offer!!
        service.explainView()
        PlatformTestUtil.waitWithEventsDispatching("Not started", { slow.running }, 30)
        assertEquals(left.text.replace("Explain ", "Explaining ").replace(" in view", "…"), service.working)
        assertNull("No bulb while it works", service.offer)
        assertEquals("Waiting for the AI tool", service.whyNotView())
        service.stopExplaining()
        settle("Not stopped") { service.working == null }
        assertFalse(slow.running)
        assertEquals(left, service.offer)

        // Another view offers only what is new in it.
        service.connect = { Connection(FakeProvider("good", sent), Tool("fake")) }
        val post = service.model!!.flows.single { it.label == "POST /orders" }
        service.chooseFlow(post.id)
        settle("The flow is not shown") { post.steps.first() in window.methods }
        service.explainView()
        settle("The flow is not explained") { service.unexplained.isEmpty }
        assertNull(service.offer)
        assertTrue(service.whyNotView()!!, service.whyNotView()!!.startsWith("Everything in this view"))
        val explained = window.explained.keys
        service.chooseFlow(null)
        settle("The whole map is not shown") { one in window.methods && service.offer != null }
        assertTrue(service.offer!!.ids.none { it in explained || it == one })

        // Turned off for the project there is no bulb, but the menu can turn it on again. Switched off in the settings there is neither.
        service.turnExplanationsOff()
        assertNull(service.offer)
        assertEquals(2, items(one).size)
        settings.state.offer = false
        assertEmpty(items(one))
    }

    fun `test the code to explain is the version on the map`() {
        val id = "shop.order.service.OrderService#cancel(long)"
        val staged = openChanges(Scope.Staged)
        val working = openChanges(Scope.Uncommitted)
        for (map in listOf(staged, working)) {
            for (member in map.model.members.filter { it.status != Status.DELETED }) {
                val source = background { map.sourceOf(member.id) }
                assertEquals(member.id, member.contentHash, source?.hash)
                assertFalse(member.id, source!!.code.isBlank())
            }
            assertNull(background { map.sourceOf("shop.Made#up()") })
        }
        val source = background { staged.sourceOf(id) }!!
        assertTrue(source.code, source.code.lines().last() == "}")
        assertTrue(source.calls.toString(), source.calls.any { it.label.startsWith("OrderRepository.") })
    }

    private val nowhere = RelativePoint(JPanel(), Point())

    private class Window : DiffMapListener {
        var explained = emptyMap<String, PictureExplanation>()
        var arrows = emptySet<String>()
        var explainedArrows = emptySet<String>()
        var flowText: String? = null
        val outOfDate get() = explained.filterValues { "Out of date" in it.title }.keys
        var reviewed = emptyMap<String, Boolean?>()
        var members = emptySet<String>()
        var methods = emptySet<String>()
        var start: String? = null
        var picture: Picture? = null
        var note: String? = null
        var selected: String? = null
        override fun mapChanged(projection: Projection, fresh: Boolean) {
            picture = projection.picture
            note = projection.flowNote
            members = projection.picture.members.map { it.id }.toSet()
            reviewed = projection.picture.members.associate { it.id to it.reviewed }
            explained = projection.picture.members.mapNotNull { m -> m.explanation?.let { m.id to it } }.toMap()
            arrows = projection.picture.edges.map { it.id }.toSet()
            explainedArrows = projection.picture.edges.filter { it.explanation != null }.map { it.id }.toSet()
            flowText = projection.picture.flow?.explanation?.text
            methods = projection.picture.members.filter { ')' in it.id }.map { it.id }.toSet()
            start = projection.picture.members.firstOrNull { m -> m.tags.any { it.text == "Start" } }?.id
        }
        override fun select(id: String) { selected = id }
        override fun messageShown(text: String) = Unit
        override fun stateChanged() = Unit
    }

    fun `test a map grows one step at a time`() {
        val map = openAt("src/main/java/shop/order/repository/JdbcOrderRepository.java", "jdbc.update")
        val cancel = "shop.order.service.OrderService#cancel(long)"
        assertFalse(map.model.members.any { it.id.endsWith("cancelOldest()") })
        background { map.addCallers(cancel) }
        assertTrue(map.model.members.any { it.id.endsWith("cancelOldest()") })
        assertTrue(map.model.members.single { it.id == cancel }.callersShown)
        assertFalse(map.model.members.any { it.id.endsWith("setStatus(OrderStatus)") })
        background { map.addCallees(cancel) }
        assertTrue(map.model.members.any { it.id.endsWith("setStatus(OrderStatus)") })
        assertEquals("nothing is added twice", map.model.members.size, map.model.members.distinctBy { it.id }.size)
    }

    fun `test several implementations are added when asked`() {
        val map = openAt("src/main/java/shop/order/service/OrderService.java", "validate(request);")
        val pay = "shop.payment.PaymentMethod#pay(long)"
        assertEmpty(map.model.edges.filter { it.from == pay })
        background { map.addImplementations(pay) }
        assertEquals(3, map.model.edges.count { it.from == pay && it.certainty == Certainty.POSSIBLE })
    }

    fun `test one of many callers can be listed and added`() {
        val map = openAt("src/main/java/shop/common/Text.java", "return value")
        val callers = background { map.listCallers(map.model.start!!) }
        assertEquals(13, callers.size)
        val email = callers.single { it.label == "CustomerForm.email(String)" }
        background { map.addCaller(map.model.start!!, email.id) }
        assertEquals(listOf(email.id), map.model.edges.map { it.from })
    }

    fun `test every changed member can be located`() {
        val map = openChanges(Scope.Uncommitted)
        for (member in map.model.members.filter { it.status == Status.CHANGED || it.status == Status.NEW }) {
            val location = background { map.locate(member.id) }!!
            assertEquals(map.model.classes.single { it.id == member.classId }.fileId, VfsUtil.getRelativePath(location.file, root))
            assertTrue(member.id, VfsUtil.loadText(location.file).startsWith(member.signature.substringBefore('(').substringBefore(':').substringBefore(' '), location.offset))
        }
        assertNull(background { map.locate("shop.order.LegacyExport#export(Order)") })
    }

    // Worked out by hand from the sample's source, before the flow code was written.

    fun `test the branch shows POST orders with its steps in source order`() {
        val map = openChanges(Scope.Branch())
        background { map.findFlows() }
        val flow = map.model.flows.single { it.label == "POST /orders" }
        assertEquals(
            listOf(
                "OrderController#create(OrderRequest)", "OrderService#placeOrder(OrderRequest)", "OrderService#validate(OrderRequest)",
                "PriceCalculator#total(List<OrderLine>, int)", "OrderRepository#save(Order)", "JdbcOrderRepository#save(Order)",
                "PaymentMethods#forType(String, long)", "PaymentMethod#pay(long)", "CardPayment#pay(long)", "PaymentClient#send(String, long)",
                "OrderService#reserve(OrderLine)", "Reservation#hold(int)",
            ),
            steps(flow),
        )
        assertEquals("lambda", flow.conditions["shop.order.service.OrderService#reserve(OrderLine)"])
        assertNull(flow.conditions["shop.order.service.OrderService#validate(OrderRequest)"])
    }

    fun `test flows of the uncommitted changes`() {
        val map = openChanges(Scope.Uncommitted)
        assertFalse(map.model.flowsSearched)
        val before = map.model
        background { map.findFlows() }
        assertTrue(map.model.flowsSearched)
        assertTrue(map.model.flowsComplete)
        assertEquals("Finding flows adds nothing to the map", before.members.map { it.id }, map.model.members.map { it.id })
        assertEquals(
            setOf("POST /orders", "DELETE /orders/{id}", "Scheduled: StaleOrderJob.cancelOldest()", "ReceiptSender.receipt()", "ReceiptSender.plugin()"),
            map.model.flows.map { it.label }.toSet(),
        )
        val counts = map.model.flows.map { it.lookHard }
        assertEquals("Look-hard flows come first", counts.sortedDescending(), counts)

        // create() is two calls away from the change, so it joins the map only when its flow is chosen.
        val create = "shop.order.controller.OrderController#create(OrderRequest)"
        assertFalse(map.model.members.any { it.id == create })
        val flow = map.model.flows.single { it.label == "POST /orders" }
        // The unchanged calls beside the change are steps too, or the flow would look complete when it is not.
        assertEquals(
            listOf("create", "placeOrder", "validate", "total", "save", "save", "forType", "pay", "pay", "send", "reserve"),
            flow.steps.map { it.substringAfter('#').substringBefore('(') },
        )
        assertEquals("total(List), hold and the pay of a wallet and a transfer", 4, flow.notFollowed)
        background { map.showFlow(flow.id) }
        val shown = map.model.members.map { it.id }.toSet()
        assertTrue(shown.containsAll(map.model.flows.single { it.id == flow.id }.steps))
        assertTrue(map.model.edges.any { it.from == create && it.to.endsWith("placeOrder(OrderRequest)") })
    }

    // Walks, worked out by hand from the source of each sample.

    fun `test a walk through POST orders`() {
        val asked = mutableListOf<List<String>>()
        assertWalk(
            """
            OrderController#create
              OrderService#placeOrder, 1/1, passed 7
                OrderService#validate, 1/6, passed 1
                PriceCalculator#total, 2/6
                  PriceCalculator#total, 1/1
                    PriceCalculator#lineTotal, 1/1, method reference, passed 2
                JdbcOrderRepository#save, 3/6, through OrderRepository#save, passed 2
                PaymentMethods#forType, 4/6, passed 3
                ? BankTransfer#pay | CardPayment#pay | WalletPayment#pay
                CardPayment#pay, 5/6, through PaymentMethod#pay, passed 1
                  PaymentClient#send, 1/1
                OrderService#reserve, 6/6, lambda, passed 3
                  Reservation#hold, 1/1
            """,
            walk("POST /orders") { choice -> asked += choice.called; choice.options.single { "CardPayment" in it } },
        )
        assertEquals(listOf(listOf("shop.payment.PaymentMethod#pay(long)")), asked)
    }

    fun `test a walk adds nothing to the map`() {
        val map = openChanges(Scope.Uncommitted)
        val before = map.model
        assertEquals(1, background { map.walkFrom("shop.order.controller.OrderController#cancel(long)", Toggles()::shows)!!.describe() }.count { "find" in it })
        assertEquals(before, map.model)
        assertNull("deleted", background { map.walkFrom("shop.order.LegacyExport#export(Order)", Toggles()::shows) })
    }

    fun `test a walk with recursion`() = assertEquals(
        listOf("Category#depth", "  Category#depth, 1/1, if, again"),
        openAt("src/main/java/shop/catalog/Category.java", "return parent").let { map -> background { map.walkFrom(map.model.start!!, Toggles()::shows)!!.describe() } },
    )

    fun `test a walk through a sample arranged by layer`() = assertEquals(
        listOf("BookController#show", "  BookService#title, 1/1", "    BookRepository#load, 1/1"),
        openAt("src/main/java/library/controller/BookController.java", "return books").let { map -> background { map.walkFrom(map.model.start!!, Toggles()::shows)!!.describe() } },
    )

    fun `test walks in Kotlin`() {
        // `label` is a property with code of its own, so it is a stop like any method.
        assertWalk(
            """
            CakeController#order
              CakeService#order, 1/1
                ? Oven#bake | StoneOven#bake
                StoneOven#bake, 1/2, through Oven#bake
                  Oven#bake, 1/2, passed 1
                    Cake#label, 1/2, passed 2
                      kt#Long.euros, 1/1
                    OvenLog#record, 2/2
                  OvenLog#record, 2/2
                JdbcCakeOrders#save, 2/2, through CakeOrders#save, passed 2
            """,
            walk("POST /cakes") { choice -> choice.options.single { "StoneOven" in it } },
        )
        assertWalk(
            """
            CakeController#cancel
              CakeService#cancel, 1/1, passed 2
                JdbcCakeOrders#find, 1/3, through CakeOrders#find
                kt#String.slug, 2/3
                JdbcCakeOrders#save, 3/3, through CakeOrders#save, passed 2
            """,
            walk("DELETE /cakes/{id}"),
        )
    }

    fun `test a walk through Java and Kotlin`() = assertWalk(
        """
        GarageController#repair, passed 1
          kt#clean, 1/3
          GarageService#repair, 2/3, passed 3
            MemoryStore#load, 1/3, through CarStore#load, passed 1
            kt#clean, 2/3
            Car#park, 3/3
              Places#taken, 1/1
          Companion#report, 3/3
            Places#taken, 1/1
        """,
        walk("GET /repair"),
    )

    fun `test walks in TypeScript`() {
        assertWalk("""
            ts#GET /books/:id
              ts#findBook, 1/1
                ts:Shelf#find, 1/1
            """, walk("GET /books/:id"))
        assertWalk("""
            ts#create
              ts#addBook, 1/1
                ts:Shelf#add, 1/1
            """, walk("POST /books"))
    }

    fun `test callers in Python always come in the same order`() {
        val map = openChanges(Scope.Uncommitted)
        val callers = map.model.members.filter { it.status != Status.DELETED }.map { member -> background { map.listCallers(member.id) }.map { it.path } }
        assertTrue("Some are called from several files", callers.any { it.distinct().size > 1 })
        callers.forEach { assertEquals(it.sorted(), it) }
    }

    fun `test walks in Python`() {
        assertWalk("""
            py#add_book
              ? py:Shelf#add | py:LockedShelf#add
              py:Shelf#add, 1/1, passed 1
            """, walk("POST /books") { choice -> choice.options.single { ":Shelf" in it } })
        assertWalk("""
            py#top-level code, passed 1
              py:Till#take, 1/2
                py:Till#keep, 1/1
              py#load, 2/2
                ? py:Shelf#add | py:LockedShelf#add
                py:LockedShelf#add, 1/1, loop, through py:Shelf#add
            """, walk("Runs start.py") { choice -> choice.options.single { "Locked" in it } })
    }

    fun `test walks in Groovy`() {
        // `new Show(title: title, price: 900, row: 3)` sets three properties.
        assertWalk("""
            ShowController#sell, passed 4
              BoxOffice#sell, 1/1, passed 1
                Till#charge, 1/1
            """, walk("POST /shows/{title}"))
        val all = openAt("src/main/groovy/cinema/BoxOffice.groovy", "shows.each { refund").let { map -> background { map.walkFrom(map.model.start!!, Toggles()::shows)!!.describe { it.options.first() } } }
        // `refund` is called twice, with another method in between.
        assertEquals(listOf("refund", "label", "refund"), all.drop(1).filter { it.startsWith("  ") && it[2] != ' ' }.map { it.substringAfter('#').substringBefore(',') })
        assertEquals(listOf("1/3", "2/3", "3/3"), all.drop(1).filter { it.startsWith("  ") && it[2] != ' ' }.map { it.split(", ")[1] })
    }

    fun `test a walk in a flow opens nothing new, and one without a flow can be explained`() {
        val service = DiffMapService.of(project)
        val window = Window()
        ProjectLevelVcsManager.getInstance(project).setDirectoryMappings(listOf(VcsDirectoryMapping(root.path, "Git")))
        background { GitRepositoryManager.getInstance(project).updateAllRepositories() }
        fun settle(what: String, done: () -> Boolean = { true }) =
            PlatformTestUtil.waitWithEventsDispatching(what, { !service.busy && !service.explainingNow && done() }, 30)
        service.connect = { Connection(FakeProvider("good", mutableListOf()), Tool("fake")) }
        service.confirm = { _, _ -> true }
        service.notify = { _, _ -> }
        service.forgetExplanations()
        service.attach(window)
        settle("No map") { window.methods.size == 16 && service.model!!.flowsSearched }

        var outside = 0
        for (flow in service.model!!.flows) {
            service.chooseFlow(flow.id)
            settle("No flow") { flow.steps.first() in window.methods }
            val alone = window.methods.toSet()
            service.walkFrom(flow.steps.first())
            settle("No walk") { service.walking != null }
            while (!service.walking!!.stop.ended) {
                val stop = service.walking!!.stop
                assertTrue("${stop.id} in ${flow.label}", stop.id in flow.steps)
                assertEquals(flow.label, alone, window.methods.toSet())
                outside += stop.outside + stop.othersOutside
                val options = service.walking!!.options
                assertTrue(options.all { it.first in flow.steps })
                if (options.isEmpty()) service.walkNext() else service.walkChoose(options.first().first)
                settle("Next did nothing")
            }
            service.endWalk()
        }
        assertTrue("What is left out is counted", outside > 0)

        // Without a flow, the walk brings methods that are not on the map itself.
        val post = service.model!!.flows.single { it.label == "POST /orders" }.steps.first()
        service.chooseFlow(null)
        settle("Still in the flow") { post !in window.methods }
        service.walkFrom(post)
        settle("No walk") { service.walking != null }
        repeat(2) { service.walkNext() }
        settle("Not two calls on")
        val connections = service.unexplained.connections.map { "${it.from} -> ${it.to}" }
        assertTrue(connections.toString(), connections.any { it.startsWith(post) })
        service.explainView()
        settle("Not explained") { service.unexplained.isEmpty }
        assertNull(service.explainNote)
        assertTrue(post in window.explained)
        service.endWalk()
    }

    fun `test POST orders is walked with the buttons, and the map is the same afterwards`() {
        val service = DiffMapService.of(project)
        val window = Window()
        ProjectLevelVcsManager.getInstance(project).setDirectoryMappings(listOf(VcsDirectoryMapping(root.path, "Git")))
        background { GitRepositoryManager.getInstance(project).updateAllRepositories() }
        fun settle(what: String, done: () -> Boolean = { true }) = PlatformTestUtil.waitWithEventsDispatching(what, { !service.busy && done() }, 30)
        service.attach(window)
        settle("No map") { window.methods.size == 16 && service.model!!.flowsSearched }
        val bar = WalkBar(service)
        assertFalse(bar.isVisible)
        fun press(name: String) {
            bar.update()
            val button = UIUtil.findComponentsOfType(bar, JButton::class.java).single { it.text.startsWith("$name (") }
            assertTrue("$name can be pressed", button.isEnabled)
            button.doClick()
            settle("$name did nothing")
            bar.update()
        }
        fun short(id: String) = service.nameOf(id).removeSuffix("()")
        fun choose(): Boolean {
            val card = service.walking!!.options.firstOrNull { "CardPayment" in it.first } ?: return false
            service.walkChoose(card.first)
            settle("Not chosen")
            return true
        }

        val before = window.picture!!
        val model = service.model!!
        val post = model.flows.single { it.label == "POST /orders" }.steps.first()
        service.walkFrom(post)
        settle("No walk") { service.walking != null }
        assertEquals(post, window.selected)
        assertTrue("The start is not one of the changes", post !in before.members.map { it.id } && post in window.methods)

        val places = mutableListOf(window.picture!!)
        val names = mutableListOf(short(post))
        while (service.walking!!.canGoOn || service.walking!!.options.isNotEmpty()) {
            if (!choose()) press("Next")
            val walking = service.walking!!
            assertEquals("The current method is selected", walking.stop.id, window.selected)
            assertCard(service)
            assertTrue("and on the map: ${walking.stop.path}", window.methods.containsAll(walking.stop.path))
            assertEquals(walking.stop.path, window.picture!!.walk!!.path)
            if (!walking.stop.ended && walking.stop.choice == null) assertFalse("The call is marked: ${walking.stop.id}", window.picture!!.walk!!.edges.isEmpty())
            places += window.picture!!
            if (!walking.stop.ended) names += short(walking.stop.id)
        }
        assertTrue(service.walking!!.stop.ended)
        assertEquals(
            listOf(
                "OrderController.create", "OrderService.placeOrder", "OrderService.validate", "PriceCalculator.total", "PriceCalculator.total", "PriceCalculator.lineTotal",
                "JdbcOrderRepository.save", "PaymentMethods.forType", "OrderService.placeOrder", "CardPayment.pay", "PaymentClient.send", "OrderService.reserve", "Reservation.hold",
            ),
            names,
        )

        // All the way back shows every place as it was.
        val visited = places.last().members.map { it.id }.toSet()
        for (place in places.dropLast(1).asReversed()) {
            press("Back")
            assertEquals(place.walk, window.picture!!.walk)
        }
        assertFalse(service.walking!!.canGoBack)
        assertEquals("What was walked to stays until the end", visited, window.picture!!.members.map { it.id }.toSet())
        press("End")
        assertNull(service.walking)
        assertFalse(bar.isVisible)
        assertEquals(before, window.picture)
        assertEquals(model, service.model)

        // Pressed again and again without waiting, and ended in between.
        service.walkFrom(post)
        settle("No second walk") { service.walking != null }
        repeat(3) { service.walkNext() }
        settle("Not three calls on")
        assertEquals("PriceCalculator.total", short(service.walking!!.stop.id))
        service.pressWalk("return", "1")
        settle("Not returned")
        assertEquals("OrderService.placeOrder", short(service.walking!!.stop.id))
        repeat(3) { service.walkNext() }
        service.endWalk()
        settle("Still busy")
        assertNull("A press before the end does not bring the walk back", service.walking)
        assertEquals(before, window.picture)

        // In a flow on its own too.
        val flow = model.flows.single { it.label == "POST /orders" }
        service.chooseFlow(flow.id)
        settle("No flow") { post in window.methods }
        val alone = window.picture
        service.walkFrom(post)
        settle("No walk in the flow") { service.walking != null }
        press("Next")
        press("Next")
        press("Skip")
        assertEquals("Validate calls nothing, so its caller goes on", "PriceCalculator.total", short(service.walking!!.stop.id))
        press("Out")
        press("Out")
        assertEquals(post, service.walking!!.stop.id)
        press("Next")
        assertTrue(service.walking!!.stop.ended)
        press("End")
        assertEquals(alone, window.picture)

        // Into boxes that are collapsed, which are collapsed again afterwards.
        service.chooseFlow(null)
        settle("Still in the flow") { post !in window.methods }
        service.change { options -> options.copy(collapsed = window.picture!!.groups.map { it.id }.toSet()) }
        val shut = window.picture!!
        assertTrue(shut.groups.isNotEmpty() && shut.groups.all { it.collapsed } && shut.members.isEmpty())
        service.walkFrom(post)
        settle("No walk into collapsed boxes") { service.walking != null }
        press("Next")
        press("Next")
        assertTrue("Every method on the way is open", window.methods.containsAll(service.walking!!.stop.path))
        assertTrue("Other groups stay shut", window.picture!!.groups.any { it.collapsed })
        assertFalse(service.lookingUp)
        press("End")
        assertEquals(shut, window.picture)

        // Another map ends it.
        service.walkFrom(post)
        settle("No walk before refreshing") { service.walking != null }
        service.refresh()
        assertNull(service.walking)
        settle("Not refreshed")
    }

    fun `test a slow lookup says so and can be cancelled`() {
        val program = Program { root }
        REMOTE_LANGUAGES.point.registerExtension(program, testRootDisposable)
        // Only the first method is a change, so nobody has asked about the last ones yet.
        fun git(vararg arguments: String) = assertEquals(
            0, ProcessBuilder(listOf("git", "-c", "user.name=Test", "-c", "user.email=test@example.com") + arguments).directory(File(root.path)).start().waitFor(),
        )
        File(root.path, "Deep.lines").writeText((1..8).joinToString("") { "Deep.m$it = ${if (it < 8) "Deep.m${it + 1}" else ""}\n" })
        git("add", "Deep.lines")
        git("commit", "-qm", "Deep", "--", "Deep.lines")
        File(root.path, "Till.lines").writeText("Till.pay = Deep.m1\n")
        VfsUtil.markDirtyAndRefresh(false, true, true, root)
        val service = DiffMapService.of(project)
        val window = Window()
        ProjectLevelVcsManager.getInstance(project).setDirectoryMappings(listOf(VcsDirectoryMapping(root.path, "Git")))
        background { GitRepositoryManager.getInstance(project).updateAllRepositories() }
        fun until(what: String, done: () -> Boolean) = PlatformTestUtil.waitWithEventsDispatching(what, done, 30)
        service.attach(window)
        until("No map") { !service.busy && "Till#pay()" in window.methods && service.model!!.flowsSearched }
        val before = window.picture!!
        val bar = WalkBar(service)
        fun end() = UIUtil.findComponentsOfType(bar, JButton::class.java).single { it.text.endsWith("(Esc)") }

        service.walkFrom("Till#pay()")
        until("No walk") { !service.busy && service.walking != null }
        // From here on the program takes its time.
        val gate = CompletableDeferred<Unit>()
        program.gate = gate
        var pressed = 0
        while (!service.lookingUp && pressed++ < 8) {
            service.walkNext()
            until("Neither there nor looking") { service.lookingUp || !service.busy }
        }
        assertTrue("It says that it is looking", service.lookingUp)
        val at = service.walking!!.stop
        val picture = window.picture
        val card = service.walkCard()!!
        assertTrue(card.waiting)
        assertEquals(listOf("END"), card.buttons.filter { it.enabled }.map { it.press })
        bar.update()
        assertEquals("Cancel (Esc)", end().text)
        end().doClick()
        assertFalse(service.lookingUp)
        until("Still busy after cancelling") { !service.busy }
        assertEquals("The walk stays where it was", at, service.walking!!.stop)
        assertEquals(picture, window.picture)
        bar.update()
        assertEquals("End (Esc)", end().text)
        assertCard(service)

        // The same press works once there is an answer, and so does one that was waiting for it.
        service.walkNext()
        until("Not looking again") { service.lookingUp }
        gate.complete(Unit)
        until("No answer") { !service.busy }
        until("Still says that it is looking") { !service.lookingUp }
        assertEquals(at.path.size + 1, service.walking!!.stop.path.size)
        service.walkBack()
        until("Not back") { !service.busy }
        assertEquals("The cancelled press is not one to undo", at, service.walking!!.stop)
        service.endWalk()
        until("Still busy") { !service.busy }
        assertEquals(before, window.picture)
    }

    /** The controls on the map offer the same as the walk allows. */
    private fun assertCard(service: DiffMapService) {
        val walking = service.walking!!
        val card = service.walkCard()!!
        assertEquals(mapOf("NEXT" to walking.canGoOn, "SKIP" to walking.canSkip, "OUT" to walking.canGoOut, "BACK" to walking.canGoBack, "END" to true), card.buttons.associate { it.press to it.enabled })
        assertEquals(walking.options.map { it.first }, card.options.map { it.id })
        assertEquals(walking.stop.passed + walking.stop.library + walking.stop.unresolved, card.notEntered)
        assertTrue(card.details, card.details.endsWith("Likely path, from code"))
        assertNull("Not a link to where it is", card.way.last().id)
    }

    private fun assertWalk(expected: String, walked: String) = assertEquals(expected.trimIndent().trim(), walked)

    private fun walk(flow: String, pick: (Choice) -> String = { throw AssertionError("asked for $it") }): String {
        val map = openChanges(Scope.Uncommitted)
        background { map.findFlows() }
        val start = map.model.flows.singleOrNull { it.label == flow }?.steps?.first() ?: throw AssertionError("$flow in ${map.model.flows.map { it.label }}")
        return background { map.walkFrom(start, Toggles()::shows)!!.describe(pick) }.joinToString("\n")
    }

    fun `test flows from the caret are searched when asked`() {
        val map = openAt("src/main/java/shop/order/repository/JdbcOrderRepository.java", "jdbc.update")
        assertEmpty(map.model.flows)
        background { map.findFlows() }
        assertEquals(
            setOf("POST /orders", "DELETE /orders/{id}", "Scheduled: StaleOrderJob.cancelOldest()"), map.model.flows.map { it.label }.toSet(),
        )
    }

    fun `test a method nothing reaches is its own flow`() {
        val map = openAt("src/main/java/shop/catalog/Catalog.java", "return category")
        background { map.findFlows() }
        assertEquals(listOf("Catalog.isDeep()"), map.model.flows.map { it.label })
        assertEquals(listOf("Catalog#isDeep(Category)", "Category#depth()"), steps(map.model.flows.single()))
    }

    fun `test where to look hard in the uncommitted changes`() {
        val map = openChanges(Scope.Uncommitted)
        background { map.findFlows() }
        fun reasons(id: String) = map.model.members.single { it.id == "shop.$id" }.attention?.reasons.orEmpty()
        val untested = "No test found calling this"
        assertEquals(listOf("Writes to database"), reasons("order.repository.JdbcOrderRepository#save(Order)"))
        assertEmpty(reasons("order.repository.JdbcOrderRepository#find(long)"))
        assertEquals(listOf("Access rule changed", untested), reasons("order.controller.OrderController#cancel(long)"))
        assertEquals(listOf("Method deleted"), reasons("order.LegacyExport#export(Order)"))
        assertEquals("placesAnOrder() reaches both", listOf("Validation removed"), reasons("order.service.OrderService#validate(OrderRequest)"))
        assertEquals(listOf("Empty catch block", "Calls over HTTP"), reasons("payment.PaymentClient#send(String, long)"))
        assertEquals(listOf(untested), reasons("notification.ReceiptSender#receipt(Order)"))
        assertEmpty("Existing code is not blamed for missing tests", reasons("notification.StaleOrderJob#cancelOldest()"))
    }

    fun `test a changed public signature`() {
        val map = openChanges(Scope.Branch(includeUncommitted = false))
        val reasons = map.model.members.single { it.id == "shop.payment.PaymentMethods#forType(String, long)" }.attention!!.reasons
        assertEquals(listOf("Public signature changed"), reasons)
    }

    fun `test layers come from Spring annotations`() {
        val layers = changes(Scope.Branch()).files.associate { it.name to it.layer }
        assertEquals("Controller", layers["OrderController.java"])
        assertEquals("Service", layers["OrderService.java"])
        assertEquals("Repository", layers["JdbcOrderRepository.java"])
        assertNull("A plain interface has no annotation, so nothing is guessed", layers["OrderRepository.java"])
        assertNull(layers["PaymentMethods.java"])
    }

    private fun steps(flow: MapFlow) = flow.steps.map { it.substringBefore('#').substringAfterLast('.') + "#" + it.substringAfter('#') }

    fun `test files written outside the IDE are read again`() {
        val file = file("src/main/java/shop/payment/PaymentClient.java")
        val text = VfsUtil.loadText(file)
        File(file.path).writeText(text.replaceFirst("void send(", "void added() {}\n\n    void send("))
        assertTrue(changes(Scope.Uncommitted).members.any { it.id == "shop.payment.PaymentClient#added()" })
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

    fun `test methods searched together have the same callers as each on its own`() {
        val scope = GlobalSearchScope.projectScope(project)
        fun describe(search: CallerSearch) = Triple(search.callers.map { it.id }.toSet(), search.viaParent, search.complete)
        val compared = ReadAction.nonBlocking<Int> {
            val classes = FileTypeIndex.getFiles(JavaFileType.INSTANCE, scope).flatMap { classesIn(PsiManager.getInstance(project).findFile(it) as PsiJavaFile) }
            val methods = classes.flatMap(::membersOf).filter { it.kind == MemberKind.METHOD && it.elements.size == 1 }
            for (group in methods.groupBy { (it.elements.single() as PsiMethod).name }.values) {
                val together = findCallersTogether(group.map { it.elements.single() as PsiMethod }, project, scope, limit = 500) { it.containingFile.virtualFile in scope }
                val alone = group.map { findCallers(it, scope, limit = 500) { element -> element.containingFile.virtualFile in scope } }
                assertEquals(group.map { it.id }.toString(), alone.map(::describe), together!!.map(::describe))
            }
            val busy = methods.single { it.id == "shop.common.Text#clean(String)" }
            assertNull(findCallersTogether(listOf(busy.elements.single() as PsiMethod), project, scope, limit = 5) { true })
            methods.size
        }.inSmartMode(project).submit(AppExecutorUtil.getAppExecutorService())
        assertTrue(PlatformTestUtil.waitForFuture(compared, 60_000) > 20)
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

    private fun mapAt(path: String, text: String) = openAt(path, text).model

    private fun openAt(path: String, text: String): DiffMap {
        val file = file(path)
        val offset = VfsUtil.loadText(file).indexOf(text)
        return background { analyzer.mapFromCaret(file, offset, git.read(Scope.Uncommitted, analyzer::handles)) }
    }

    private fun changes(scope: Scope) = openChanges(scope).model

    private fun openChanges(scope: Scope) = background { analyzer.mapChanges(git.read(scope, analyzer::handles)) }

    private fun check(name: String, model: MapModel) {
        val expected = File(System.getProperty("diffmap.testData"), "expected/$name.json").readText()
        // The box of a file starts with the folder it is in, which is a temporary one here.
        assertEquals(expected.trim(), describe(model).replace("file:${root.name}/", "file:"))
    }

    private fun open(sample: String) {
        val folder = FileUtil.createTempDirectory("diffmap", sample, true).canonicalFile
        val build = ProcessBuilder("sh", File(System.getProperty("diffmap.samples"), "build.sh").path, sample, folder.path)
            .redirectErrorStream(true).start()
        val output = build.inputStream.bufferedReader().readText()
        assertEquals(output, 0, build.waitFor())

        root = LocalFileSystem.getInstance().refreshAndFindFileByIoFile(folder)!!
        VfsUtil.markDirtyAndRefresh(false, true, true, root)
        PsiTestUtil.addContentRoot(module, root)
        for (language in listOf("java", "kotlin", "groovy")) {
            root.findFileByRelativePath("src/main/$language")?.let { PsiTestUtil.addSourceRoot(module, it) }
            root.findFileByRelativePath("src/test/$language")?.let { PsiTestUtil.addSourceRoot(module, it, true) }
        }
        val home = System.getProperty("java.home")
        VfsRootAccess.allowRootAccess(testRootDisposable, home)
        val jdk = JavaSdk.getInstance().createJdk("test", home, false)
        WriteAction.runAndWait<Throwable> { ProjectJdkTable.getInstance().addJdk(jdk, testRootDisposable) }
        ModuleRootModificationUtil.setModuleSdk(module, jdk)
        if (root.findFileByRelativePath("src/main/kotlin") != null) {
            // The IDE's own copy of Kotlin's standard library.
            val library = PathManager.getJarPathForClass(Unit::class.java)!!
            VfsRootAccess.allowRootAccess(testRootDisposable, library)
            ModuleRootModificationUtil.addModuleLibrary(module, VfsUtil.getUrlForLibraryRoot(File(library)))
        }
        if (root.findFileByRelativePath("src/main/groovy") != null) {
            // The IDE's own copy of Groovy.
            val library = PathManager.getJarPathForClass(Class.forName("groovy.lang.GroovyObject"))!!
            VfsRootAccess.allowRootAccess(testRootDisposable, library)
            ModuleRootModificationUtil.addModuleLibrary(module, VfsUtil.getUrlForLibraryRoot(File(library)))
        }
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
