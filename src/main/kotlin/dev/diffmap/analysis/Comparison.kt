package dev.diffmap.analysis

import dev.diffmap.attention.reasonsForDeleted
import dev.diffmap.attention.reasonsInChange
import dev.diffmap.model.ClassKind
import dev.diffmap.model.MemberKind
import dev.diffmap.model.Status

/** How alike two bodies must be for a removed and an added method to count as one renamed method. */
private const val RENAME_SIMILARITY = 0.8

/** Bodies shorter than this look alike by chance, so the name must match as well. */
private const val MIN_RENAME_TOKENS = 12

internal data class ComparedClass(
    val id: String, val parentId: String?, val name: String, val kind: ClassKind, val status: Status,
    val reasons: List<String> = emptyList(), val hash: String = "", val abstract: Boolean = false,
)

/** [reasons] say why to look hard at the change itself. [classId] is the box it is drawn in, which for a deleted member of a renamed class is the new one. */
internal data class ComparedMember<out M : MemberVersion>(
    val member: M, val classId: String, val status: Status, val renamedFrom: String? = null, val reasons: List<String> = emptyList(),
)

internal class Comparison<out M : MemberVersion>(val classes: List<ComparedClass>, val members: List<ComparedMember<M>>)

/** Reasons to look hard at a change, in the terms of one language. */
internal interface ChangeRules<in C : ClassVersion<MemberVersion>, in M : MemberVersion> {
    fun reasonsInChange(old: M, new: M): List<String> = emptyList()
    fun reasonsInChange(old: C, new: C): List<String> = emptyList()
}

/**
 * Finds what differs between two versions of a file, from the classes in each. [rules] judge the changes. They are null
 * when the file moved from one language to another, because then nothing can be compared rule by rule. Needs a read action if
 * the versions are the IDE's own code.
 */
internal fun <C : ClassVersion<M>, M : MemberVersion> compare(old: List<C>, new: List<C>, rules: ChangeRules<C, M>?): Comparison<M> {
    val oldByName = old.associateBy { it.nameInFile }
    val newByName = new.associateBy { it.nameInFile }

    // One top-level class gone and one added in the same file is a renamed class, not a deleted and a new one.
    fun only(here: Map<String, C>, there: Map<String, C>) =
        here.filter { (name, cls) -> cls.kind != ClassKind.FILE && '.' !in name && name !in there }.keys.singleOrNull()
    val gone = only(oldByName, newByName)
    val added = only(newByName, oldByName)
    fun oldNameOf(name: String): String =
        if (gone != null && added != null && (name == added || name.startsWith("$added."))) gone + name.removePrefix(added) else name

    val classes = mutableListOf<ComparedClass>()
    val members = mutableListOf<ComparedMember<M>>()
    fun add(before: C?, after: C?) {
        val cls = after ?: before!!
        val header = cls.header
        val status = when {
            before == null -> Status.NEW
            after == null -> Status.DELETED
            before.header != header -> Status.CHANGED
            else -> Status.EXISTING
        }
        val reasons = if (before != null && after != null) rules?.reasonsInChange(before, after).orEmpty() else emptyList()
        classes += ComparedClass(cls.id, cls.parentId, cls.name, cls.kind, status, reasons, hashOf(header), cls.kind == ClassKind.CLASS && cls.isAbstract)
        members += compareMembers(cls.id, before?.members.orEmpty(), after?.members.orEmpty(), rules)
    }
    for ((name, after) in newByName) add(oldByName[oldNameOf(name)], after)
    val matched = newByName.keys.map(::oldNameOf).toSet()
    for ((name, before) in oldByName) if (name !in matched) add(before, null)
    return Comparison(classes, members)
}

/** The same in both versions even if the class was renamed or moved to another package. */
private fun MemberVersion.key(): String =
    if (kind == MemberKind.CONSTRUCTOR && '(' in signature) "(" + signature.substringAfter('(') else id.substringAfter('#')

private fun <M : MemberVersion> compareMembers(classId: String, old: List<M>, new: List<M>, rules: ChangeRules<*, M>?): List<ComparedMember<M>> {
    val before = old.associateBy { it.key() }
    val after = new.associateBy { it.key() }
    val removed = old.filter { it.key() !in after }.toMutableList()

    val current = new.mapNotNull { member ->
        val previous = before[member.key()]
        when {
            previous != null -> {
                // A constructor takes the name of its class.
                val oldName = previous.signature.takeIf { member.kind == MemberKind.CONSTRUCTOR && it != member.signature }
                if (previous.tokens == member.tokens) null else ComparedMember(member, classId, Status.CHANGED, oldName, rules?.reasonsInChange(previous, member).orEmpty())
            }
            else -> {
                val origin = removed.filter { isSameMethod(it, member) }.maxByOrNull { similarity(it.bodyTokens, member.bodyTokens) }
                if (origin == null) ComparedMember(member, classId, Status.NEW)
                else {
                    removed -= origin
                    ComparedMember(member, classId, Status.CHANGED, origin.signature, rules?.reasonsInChange(origin, member).orEmpty())
                }
            }
        }
    }
    val stillThere = new.flatMap { it.declared }.toSet()
    return current + removed.map { ComparedMember(it, classId, Status.DELETED, reasons = reasonsForDeleted(it, replaced = it.signature in stillThere)) }
}

private fun isSameMethod(old: MemberVersion, new: MemberVersion): Boolean {
    if (old.kind != new.kind || old.bodyTokens.isEmpty() != new.bodyTokens.isEmpty()) return false
    if (old.name != new.name && minOf(old.bodyTokens.size, new.bodyTokens.size) < MIN_RENAME_TOKENS) return false
    if (old.bodyTokens.isEmpty()) return old.name == new.name && '(' in old.signature
    return similarity(old.bodyTokens, new.bodyTokens) >= RENAME_SIMILARITY
}

/** The share of tokens two bodies have in common, in order: 1 when they are the same. */
internal fun similarity(a: List<String>, b: List<String>): Double {
    if (a.isEmpty() && b.isEmpty()) return 1.0
    val longest = maxOf(a.size, b.size)
    if (minOf(a.size, b.size) < longest * RENAME_SIMILARITY) return 0.0
    var previous = IntArray(b.size + 1)
    for (x in a) {
        val row = IntArray(b.size + 1)
        for (j in b.indices) row[j + 1] = if (x == b[j]) previous[j] + 1 else maxOf(previous[j + 1], row[j])
        previous = row
    }
    return previous[b.size].toDouble() / longest
}
