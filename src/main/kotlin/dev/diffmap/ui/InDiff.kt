package dev.diffmap.ui

import com.intellij.diff.DiffContext
import com.intellij.diff.DiffExtension
import com.intellij.diff.FrameDiffTool
import com.intellij.diff.contents.DocumentContent
import com.intellij.diff.requests.DiffRequest
import com.intellij.diff.requests.SimpleDiffRequest
import com.intellij.diff.tools.fragmented.UnifiedDiffViewer
import com.intellij.diff.tools.util.base.DiffViewerListener
import com.intellij.diff.util.Side
import com.intellij.openapi.Disposable
import com.intellij.openapi.editor.EditorFactory
import com.intellij.openapi.editor.EditorKind
import com.intellij.openapi.editor.event.EditorFactoryEvent
import com.intellij.openapi.editor.event.EditorFactoryListener
import com.intellij.openapi.fileEditor.FileEditorManager
import com.intellij.openapi.project.Project
import com.intellij.openapi.util.Disposer
import com.intellij.openapi.util.Key
import com.intellij.openapi.vfs.VirtualFile

/**
 * Where a line of the code on disk is in [text], which can be another version of the same file, such as the staged one.
 * It is the nearest line that reads the same. Without one, the number is all there is to go by. Lines count from 0.
 */
internal fun lineIn(text: String, onDisk: String, line: Int): Int {
    val lines = text.lines()
    val wanted = onDisk.lines().getOrNull(line)?.trim()
    val same = if (wanted.isNullOrEmpty()) null else lines.indices.filter { lines[it].trim() == wanted }.minByOrNull { kotlin.math.abs(it - line) }
    return same ?: line.coerceIn(0, lines.lastIndex)
}

/** Told about each viewer that the IDE makes for a diff that was opened from the map. */
private val ON_VIEWER = Key.create<(FrameDiffTool.DiffViewer) -> Unit>("dev.diffmap.diff.viewer")

internal class MapDiffExtension : DiffExtension() {
    override fun onViewerCreated(viewer: FrameDiffTool.DiffViewer, context: DiffContext, request: DiffRequest) {
        request.getUserData(ON_VIEWER)?.invoke(viewer)
    }
}

/**
 * Follows the diffs that are opened in place of the code: colours the line in them, and keeps to one tab, so that going
 * through a map does not leave a row of them. Where the IDE shows diffs in windows, those are left to the developer.
 */
internal class InDiff(private val project: Project, parent: Disposable) : Disposable {
    private val mark = LineMark(this)
    private var tab: VirtualFile? = null
    private var waiting: Disposable? = null
    private var last: DiffRequest? = null

    init {
        Disposer.register(parent, this)
    }

    /** [show] opens [request], in which [line] of [side] is to be coloured. */
    fun open(request: SimpleDiffRequest, side: Side, line: Int?, replace: Boolean, show: () -> Unit) {
        mark.clear()
        stopWaiting()
        last = request
        if (line != null) request.putUserData(ON_VIEWER) { viewer -> if (viewer is UnifiedDiffViewer) markUnified(viewer, request, side, line) }
        val document = (side.select(request.contents) as? DocumentContent)?.document
        if (document != null && line != null) {
            // The IDE makes the editors of a diff itself, some time later.
            val listening = Disposer.newDisposable(this, "Diff opened from the map")
            waiting = listening
            EditorFactory.getInstance().addEditorFactoryListener(object : EditorFactoryListener {
                override fun editorCreated(event: EditorFactoryEvent) {
                    if (event.editor.editorKind != EditorKind.DIFF || event.editor.document !== document) return
                    if (waiting === listening) waiting = null
                    mark.show(event.editor, line)
                    Disposer.dispose(listening)
                }
            }, listening)
        }
        val files = FileEditorManager.getInstance(project)
        val before = files.openFiles.toSet()
        show()
        if (!replace) return
        val new = files.openFiles.firstOrNull { it !in before && !it.isInLocalFileSystem }
        tab?.let { if (it != new && files.isFileOpen(it)) files.closeFile(it) }
        tab = new
    }

    /** A unified diff puts both versions in a text of its own, so where the line is in it is known once that is made. */
    private fun markUnified(viewer: UnifiedDiffViewer, request: DiffRequest, side: Side, line: Int) {
        viewer.addListener(object : DiffViewerListener() {
            override fun onAfterRediff() {
                if (!viewer.isContentGood) return
                viewer.removeListener(this)
                if (last !== request) return
                stopWaiting()
                mark.show(viewer.editor, viewer.transferLineToOneside(side, line))
            }
        })
    }

    private fun stopWaiting() {
        waiting?.let(Disposer::dispose)
        waiting = null
    }

    override fun dispose() = Unit
}
