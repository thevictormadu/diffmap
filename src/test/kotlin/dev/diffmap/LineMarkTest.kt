package dev.diffmap

import com.intellij.openapi.command.WriteCommandAction
import com.intellij.openapi.editor.impl.EditorImpl
import com.intellij.openapi.util.Disposer
import com.intellij.testFramework.fixtures.BasePlatformTestCase
import com.intellij.testFramework.fixtures.EditorMouseFixture
import dev.diffmap.ui.LineMark

class LineMarkTest : BasePlatformTestCase() {
    private val editor get() = myFixture.editor
    private val marked get() = editor.markupModel.allHighlighters.map { editor.document.getLineNumber(it.startOffset) }
    private lateinit var mark: LineMark

    override fun setUp() {
        super.setUp()
        myFixture.configureByText("a.txt", "zero\none\ntwo\nthree\n")
        mark = LineMark(testRootDisposable)
    }

    private fun show(line: Int) {
        editor.caretModel.moveToOffset(editor.document.getLineStartOffset(line))
        mark.show(editor, line)
        assertEquals(listOf(line), marked)
    }

    fun `test there is one at a time, and it has a colour`() {
        show(1)
        show(2)
        assertNotNull(editor.markupModel.allHighlighters.single().getTextAttributes(editor.colorsScheme)!!.backgroundColor)
        mark.show(editor, 99)
        assertEmpty("A line that is not there", marked)
    }

    fun `test it stays while the caret stays on the line, and goes when it leaves`() {
        show(1)
        editor.caretModel.moveToOffset(editor.document.getLineStartOffset(1) + 2)
        assertEquals(listOf(1), marked)
        editor.caretModel.moveToOffset(0)
        assertEmpty(marked)
    }

    fun `test a click on the same line takes it away`() {
        show(1)
        EditorMouseFixture(editor as EditorImpl).clickAt(1, 0)
        assertEmpty(marked)
    }

    fun `test typing takes it away, and nothing was selected that it could replace`() {
        show(1)
        assertFalse(editor.selectionModel.hasSelection())
        WriteCommandAction.runWriteCommandAction(project) { editor.document.insertString(editor.caretModel.offset, "x") }
        assertEmpty(marked)
        assertEquals("zero\nxone\ntwo\nthree\n", editor.document.text)
    }

    fun `test it goes with the map`() {
        val owner = Disposer.newDisposable(testRootDisposable)
        val other = LineMark(owner)
        other.show(editor, 1)
        Disposer.dispose(owner)
        assertEmpty(marked)
    }
}
