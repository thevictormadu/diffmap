package dev.diffmap.ui

import com.intellij.openapi.Disposable
import com.intellij.openapi.editor.Editor
import com.intellij.openapi.editor.EditorFactory
import com.intellij.openapi.editor.event.CaretEvent
import com.intellij.openapi.editor.event.CaretListener
import com.intellij.openapi.editor.event.DocumentEvent
import com.intellij.openapi.editor.event.DocumentListener
import com.intellij.openapi.editor.event.EditorFactoryEvent
import com.intellij.openapi.editor.event.EditorFactoryListener
import com.intellij.openapi.editor.event.EditorMouseEvent
import com.intellij.openapi.editor.event.EditorMouseListener
import com.intellij.openapi.editor.markup.HighlighterLayer
import com.intellij.openapi.editor.markup.RangeHighlighter
import com.intellij.openapi.editor.markup.TextAttributes
import com.intellij.openapi.util.Disposer
import com.intellij.ui.ColorUtil
import java.awt.Color

/** Amber, because green, blue and grey already mark changes in the editor. */
private val ON_LIGHT = Color(0xFFE2A0)
private val ON_DARK = Color(0x5C4A1C)

/**
 * Colours the line that was opened from the map, so it can be found while the keyboard is still on the map. There is one
 * at a time. It goes away with a click in that editor, an edit, or when the caret leaves the line. Used on the interface thread.
 */
internal class LineMark(parent: Disposable) : Disposable {
    private class Shown(val editor: Editor, val highlighter: RangeHighlighter, val listening: Disposable)

    private var shown: Shown? = null

    init {
        Disposer.register(parent, this)
    }

    /** [line] counts from 0. */
    fun show(editor: Editor, line: Int) {
        clear()
        if (editor.isDisposed || line !in 0 until editor.document.lineCount) return
        // The colours of the editor can be dark while the rest of the IDE is light.
        val color = if (ColorUtil.isDark(editor.colorsScheme.defaultBackground)) ON_DARK else ON_LIGHT
        // Above the line of the caret, which would hide it, and below what is selected.
        val highlighter = editor.markupModel.addLineHighlighter(line, HighlighterLayer.SELECTION - 1, TextAttributes().apply { backgroundColor = color })
        val listening = Disposer.newDisposable(this, "Line opened from the map")
        shown = Shown(editor, highlighter, listening)
        editor.addEditorMouseListener(object : EditorMouseListener {
            override fun mousePressed(event: EditorMouseEvent) = clear()
        }, listening)
        editor.caretModel.addCaretListener(object : CaretListener {
            // A file that is still opening can put the caret on the line only now.
            override fun caretPositionChanged(event: CaretEvent) {
                if (event.newPosition.line != line) clear()
            }
        }, listening)
        editor.document.addDocumentListener(object : DocumentListener {
            override fun documentChanged(event: DocumentEvent) = clear()
        }, listening)
        EditorFactory.getInstance().addEditorFactoryListener(object : EditorFactoryListener {
            override fun editorReleased(event: EditorFactoryEvent) {
                if (event.editor === editor) clear()
            }
        }, listening)
    }

    fun clear() {
        val old = shown ?: return
        shown = null
        Disposer.dispose(old.listening)
        if (!old.editor.isDisposed) old.editor.markupModel.removeHighlighter(old.highlighter)
    }

    override fun dispose() = clear()
}
