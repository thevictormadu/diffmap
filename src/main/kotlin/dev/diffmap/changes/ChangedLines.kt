package dev.diffmap.changes

import com.intellij.diff.comparison.ComparisonManager
import com.intellij.diff.comparison.ComparisonPolicy
import com.intellij.diff.comparison.DiffTooBigException
import com.intellij.openapi.progress.EmptyProgressIndicator

private const val CONTEXT = 3

/** The lines that differ, as in a patch: `-` for old ones, `+` for new ones, and a few unchanged lines around them. */
fun changedLines(old: String, new: String): String {
    val before = old.replace("\r\n", "\n")
    val after = new.replace("\r\n", "\n")
    fun lines(text: String) = if (text.isEmpty()) emptyList() else text.removeSuffix("\n").split('\n')
    val a = lines(before)
    val b = lines(after)
    if (a.isEmpty() || b.isEmpty()) return (a.map { "-$it" } + b.map { "+$it" }).joinToString("\n")
    val parts = try {
        ComparisonManager.getInstance().compareLines(before, after, ComparisonPolicy.DEFAULT, EmptyProgressIndicator())
    } catch (_: DiffTooBigException) {
        return (a.map { "-$it" } + b.map { "+$it" }).joinToString("\n")
    }
    return buildList {
        var shown = 0 // Lines of the new text that are already in the result.
        parts.forEachIndexed { i, part ->
            // The IDE counts the empty line after the last line break too.
            val start = minOf(part.startLine2, b.size)
            val end = minOf(part.endLine2, b.size)
            val from = maxOf(shown, start - CONTEXT)
            if (from > shown) add("…")
            b.subList(from, start).forEach { add(" $it") }
            a.subList(minOf(part.startLine1, a.size), minOf(part.endLine1, a.size)).forEach { add("-$it") }
            b.subList(start, end).forEach { add("+$it") }
            val next = parts.getOrNull(i + 1)?.startLine2 ?: b.size
            shown = minOf(end + CONTEXT, next, b.size)
            b.subList(end, shown).forEach { add(" $it") }
        }
    }.joinToString("\n")
}
