package dev.diffmap

import com.intellij.diff.DiffContentFactory
import com.intellij.diff.DiffManager
import com.intellij.diff.impl.DiffSettingsHolder.DiffSettings
import com.intellij.diff.requests.SimpleDiffRequest
import com.intellij.diff.tools.fragmented.UnifiedDiffTool
import com.intellij.diff.tools.simple.SimpleDiffTool
import com.intellij.diff.FrameDiffTool
import com.intellij.diff.util.DiffUserDataKeys
import com.intellij.diff.util.Side
import com.intellij.openapi.editor.Editor
import com.intellij.openapi.editor.EditorFactory
import com.intellij.openapi.editor.EditorKind
import com.intellij.openapi.editor.markup.HighlighterLayer
import com.intellij.openapi.fileTypes.PlainTextFileType
import com.intellij.openapi.util.Disposer
import com.intellij.openapi.util.Pair
import com.intellij.testFramework.PlatformTestUtil
import com.intellij.testFramework.fixtures.BasePlatformTestCase
import com.intellij.util.ui.AsyncProcessIcon
import dev.diffmap.ui.InDiff

/**
 * The colour in the viewers of the IDE itself. The IDE that `test` runs with cannot make them, because its library for
 * icons does not fit, so there these pass without looking. `testLocalIde` runs them for real.
 */
class InDiffTest : BasePlatformTestCase() {
    private val old = (0..60).joinToString("\n") { "line $it" }
    private val new = old.replace("line 10\n", "line ten\nmore\n").replace("line 40\n", "line forty\n")

    private val canShow by lazy {
        try {
            Disposer.dispose(AsyncProcessIcon("probe"))
            true
        } catch (_: LinkageError) {
            false
        }
    }

    /** The lines that are coloured, some time after the diff is shown, when the IDE has moved the caret. */
    private fun coloured(tool: FrameDiffTool, side: Side, line: Int): List<String> {
        val contents = DiffContentFactory.getInstance()
        val request = SimpleDiffRequest("t", contents.create(project, old, PlainTextFileType.INSTANCE), contents.create(project, new, PlainTextFileType.INSTANCE), "a", "b")
        request.putUserData(DiffUserDataKeys.SCROLL_TO_LINE, Pair.create(side, line))
        // The viewer that was used last comes first in the settings.
        val settings = DiffSettings.getSettings()
        val order = settings.diffToolsOrder
        Disposer.register(testRootDisposable) { settings.diffToolsOrder = order }
        settings.diffToolsOrder = listOf(tool.javaClass.name)
        val panel = DiffManager.getInstance().createRequestPanel(project, testRootDisposable, null)
        InDiff(project, testRootDisposable).open(request, side, line, false) { panel.setRequest(request) }
        fun editors(): List<Editor> = EditorFactory.getInstance().allEditors.filter { it.editorKind == EditorKind.DIFF }
        PlatformTestUtil.waitWithEventsDispatching("The IDE did not go to the line", { editors().any { it.caretModel.logicalPosition.line > 0 } }, 20)
        PlatformTestUtil.dispatchAllEventsInIdeEventQueue()
        assertEquals("Another viewer than was asked for", if (tool == UnifiedDiffTool.INSTANCE) 1 else 2, editors().size)
        return editors().flatMap { editor ->
            editor.markupModel.allHighlighters.filter { it.layer == HighlighterLayer.SELECTION - 1 }.map { editor.document.text.lines()[editor.document.getLineNumber(it.startOffset)] }
        }
    }

    fun `test side by side`() {
        if (canShow) assertEquals(listOf("line 39"), coloured(SimpleDiffTool.INSTANCE, Side.RIGHT, 40))
    }

    fun `test unified`() {
        if (canShow) assertEquals(listOf("line 39"), coloured(UnifiedDiffTool.INSTANCE, Side.RIGHT, 40))
    }

    fun `test unified, for a changed line`() {
        if (canShow) assertEquals(listOf("line forty"), coloured(UnifiedDiffTool.INSTANCE, Side.RIGHT, 41))
    }

    fun `test unified, for a line that is gone`() {
        if (canShow) assertEquals(listOf("line 40"), coloured(UnifiedDiffTool.INSTANCE, Side.LEFT, 40))
    }
}
