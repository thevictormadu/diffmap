package dev.diffmap.explain

import java.nio.file.FileSystems
import java.nio.file.Path
import java.nio.file.PathMatcher
import java.util.regex.PatternSyntaxException

/**
 * Files that must never be sent, one pattern on each line. A pattern without a slash matches a name anywhere.
 * A leading slash starts at the top of the repository. A folder covers everything in it.
 */
class Excludes(text: String) {
    private val matchers: List<PathMatcher> = patterns(text).flatMap { it.globs() }.map { FileSystems.getDefault().getPathMatcher("glob:$it") }

    fun matches(path: String): Boolean = Path.of(path).let { file -> matchers.any { it.matches(file) } }

    companion object {
        private fun patterns(text: String) = text.lines().map { it.trim() }.filter { it.isNotEmpty() && !it.startsWith("#") }

        private fun String.globs(): List<String> {
            val pattern = trim('/').removePrefix("**/")
            // A glob `**/` needs at least one folder, so the top of the repository is asked for separately.
            val places = if (startsWith("/")) listOf(pattern) else listOf(pattern, "**/$pattern")
            return places.flatMap { listOf(it, "$it/**") }
        }

        /** What is wrong with the patterns, or null. */
        fun problem(text: String): String? = patterns(text).firstNotNullOfOrNull { pattern ->
            try {
                Excludes(pattern)
                null
            } catch (e: PatternSyntaxException) {
                "“$pattern” is not a valid pattern: ${e.description}"
            }
        }
    }
}

class Masked(val text: String, val count: Int)

private const val MASK = "***"
private const val NAMES = """(?:password|passwd|passphrase|pwd|secret|token|api_?-?key|credential|private_?-?key|access_?-?key)"""

/**
 * Each pattern keeps its first group, if it has one, and hides the rest. A choice that repeats has to be possessive, `(?:a|b)++`:
 * otherwise Java goes one call deeper for each character, and a long text ends in a stack overflow.
 */
private val SECRETS = listOf(
    // A name that says so, followed by a text: `password = "…"`, `setApiKey("…")`, `put("secret", "…")`
    Regex("(?i)($NAMES\\w*\"?\\s*(?:=|,|:|\\()\\s*)(?:\"\"\"[\\s\\S]*?\"\"\"|\"(?:[^\"\\\\\\n]++|\\\\.)++\")"),
    Regex("""-----BEGIN [A-Z ]*PRIVATE KEY-----[\s\S]*?(?:-----END [A-Z ]*PRIVATE KEY-----|$)"""),
    Regex("""(://[^\s:/"@]+:)[^\s/"@]+(?=@)"""),
    Regex("""(?i)(\b(?:bearer|basic)\s+)[A-Za-z0-9._~+/=-]{6,}"""),
    Regex("""\beyJ[A-Za-z0-9_-]+\.[A-Za-z0-9_-]+(?:\.[A-Za-z0-9_-]+)?"""),
    Regex("""\b(?:AKIA|ASIA)[A-Z0-9]{16}\b"""),
    Regex("""\b(?:gh[pousr]_|github_pat_|glpat-|sk-|xox[abprs]-|AIza)[A-Za-z0-9_-]{10,}"""),
    // A long run of letters and digits together is a key or a hash, not a word.
    Regex("""(?<=")(?=[^"]*\d)(?=[^"]*[A-Za-z])[A-Za-z0-9+/=_-]{32,}(?=")"""),
)

/** Hides obvious secrets. It cannot know every kind, which is why the preview shows the text itself. */
fun mask(code: String): Masked {
    var count = 0
    val text = SECRETS.fold(code) { text, pattern ->
        pattern.replace(text) { found ->
            val kept = found.groupValues.getOrElse(1) { "" }
            val hidden = found.value.removePrefix(kept)
            if (MASK in hidden) return@replace found.value
            count++
            kept + if (hidden.startsWith("\"")) "\"$MASK\"" else MASK
        }
    }
    return Masked(text, count)
}

/** How many hidden secrets are in a part of a masked text. */
fun countMasks(text: String) = text.split(MASK).size - 1
