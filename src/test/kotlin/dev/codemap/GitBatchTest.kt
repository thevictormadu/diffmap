package dev.codemap

import dev.codemap.changes.ChangesException
import dev.codemap.changes.readBatch
import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Test

/** Reading many files from one Git process. */
class GitBatchTest {
    private fun answer(vararg files: String) = files.joinToString("") { "0123abc blob ${it.toByteArray().size}\n$it\n" }.toByteArray()

    @Test fun `files are split by their size in bytes`() {
        val files = listOf("class A {}\n", "", "// \u00e9\u4e16\uD83D\uDE00 no line break at the end", "0123abc blob 4\nfake\n")
        assertEquals(files, readBatch(answer(*files.toTypedArray()), files.size))
        assertEquals(listOf("a\nb\n"), readBatch(answer("a\r\nb\r\n"), 1))
    }

    @Test fun `a missing or cut off file is an error`() {
        assertThrows(ChangesException::class.java) { readBatch("HEAD:A.java missing\n".toByteArray(), 1) }
        assertThrows(ChangesException::class.java) { readBatch(answer("class A {}").copyOf(20), 1) }
        assertThrows(ChangesException::class.java) { readBatch(answer("class A {}"), 2) }
    }
}
