package dev.codemap.attention

import dev.codemap.analysis.MemberVersion
import dev.codemap.flow.Mapping
import dev.codemap.model.Attention
import dev.codemap.model.AttentionLevel
import dev.codemap.model.MemberKind

/*
 * Fixed rules say where to look hard, and each gives its reason in words. The words are the same in every language. A
 * method without a reason is only one that no rule matched, which says nothing about whether it is right.
 */

internal const val WRITES = "Writes to database"
internal const val TRANSACTION = "Transaction rule changed"
internal const val ACCESS = "Access rule changed"
internal const val EMPTY_CATCH = "Empty catch block"
internal const val SWALLOWED = "Exception swallowed"
internal const val TO_NULL = "Error turned into null"
internal const val HTTP = "Calls over HTTP"
internal const val MESSAGE = "Sends a message"
internal const val FILES = "Uses files"
internal const val STORAGE = "Uses browser storage"
internal const val PROCESS = "Starts a process"
internal const val DELETED = "Method deleted"
internal const val VALIDATION = "Validation removed"
internal const val CONDITION = "Condition removed"
internal const val SIGNATURE = "Public signature changed"
internal const val ENDPOINT_PATH = "Endpoint path changed"
internal const val ENDPOINT_VERB = "Endpoint method changed"
internal const val ENDPOINT_GONE = "Endpoint removed"
internal const val UNTESTED = "No test found calling this"

/** The order reasons are shown in. */
private val ORDER = listOf(
    WRITES, TRANSACTION, ACCESS, EMPTY_CATCH, SWALLOWED, TO_NULL, HTTP, MESSAGE, FILES, STORAGE, PROCESS,
    DELETED, VALIDATION, CONDITION, SIGNATURE, ENDPOINT_PATH, ENDPOINT_VERB, ENDPOINT_GONE, UNTESTED,
)

internal fun ordered(reasons: Iterable<String>) = reasons.distinct().sortedBy(ORDER::indexOf)

internal fun attentionOf(reasons: List<String>): Attention? =
    if (reasons.isEmpty()) null else Attention(AttentionLevel.LOOK_HARD, ordered(reasons))

/** [replaced] is true when the method is still there, but now only reads or sets its field. */
internal fun reasonsForDeleted(member: MemberVersion, replaced: Boolean): List<String> =
    if (member.kind == MemberKind.METHOD && !replaced) listOf(DELETED) else emptyList()

internal val WRITING_SQL = Regex(
    """\s*(insert\s+into|update\s+\S+(\s+(as\s+)?\w+)?\s+set|delete\s+from|merge\s+into|replace\s+into|truncate\s+table|(create|alter|drop)\s+(table|index|view))\b.*""",
    setOf(RegexOption.IGNORE_CASE, RegexOption.DOT_MATCHES_ALL),
)

internal fun mappingReasons(was: Mapping?, now: Mapping?, onClass: Boolean): List<String> = buildList {
    when {
        was == now -> Unit
        // A path added to or removed from a class changes the path of every endpoint in it.
        onClass -> add(ENDPOINT_PATH)
        was == null -> Unit
        now == null -> add(ENDPOINT_GONE)
        else -> {
            if (was.paths != now.paths) add(ENDPOINT_PATH)
            if (was.verb != now.verb) add(ENDPOINT_VERB)
        }
    }
}
