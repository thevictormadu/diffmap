package dev.codemap.analysis

import com.intellij.psi.PsiClass
import com.intellij.psi.PsiJavaFile
import com.intellij.psi.PsiMethod
import dev.codemap.attention.reasonsForDeleted
import dev.codemap.attention.reasonsInChange
import dev.codemap.model.ClassKind
import dev.codemap.model.MemberKind
import dev.codemap.model.Status

/** How alike two bodies must be for a removed and an added method to count as one renamed method. */
private const val RENAME_SIMILARITY = 0.8

/** Bodies shorter than this look alike by chance, so the name must match as well. */
private const val MIN_RENAME_TOKENS = 12

internal data class ComparedClass(
    val id: String, val parentId: String?, val name: String, val kind: ClassKind, val status: Status,
    val reasons: List<String> = emptyList(), val hash: String = "",
)

/** [reasons] say why to look hard at the change itself. */
internal data class ComparedMember(
    val member: JavaMember, val status: Status, val renamedFrom: String? = null, val reasons: List<String> = emptyList(),
)

internal class Comparison(val classes: List<ComparedClass>, val members: List<ComparedMember>)

/** Finds what differs between two versions of a file. Needs a read action. */
internal fun compareJava(old: PsiJavaFile?, new: PsiJavaFile?): Comparison {
    val oldByName = old?.let(::classesIn).orEmpty().associateBy { it.nameInFile() }
    val newByName = new?.let(::classesIn).orEmpty().associateBy { it.nameInFile() }

    // One top-level class gone and one added in the same file is a renamed class, not a deleted and a new one.
    val gone = oldByName.keys.filter { '.' !in it && it !in newByName }.singleOrNull()
    val added = newByName.keys.filter { '.' !in it && it !in oldByName }.singleOrNull()
    fun oldNameOf(name: String): String =
        if (gone != null && added != null && (name == added || name.startsWith("$added."))) gone + name.removePrefix(added) else name

    val classes = mutableListOf<ComparedClass>()
    val members = mutableListOf<ComparedMember>()
    fun add(before: PsiClass?, after: PsiClass?) {
        val cls = after ?: before!!
        val status = when {
            before == null -> Status.NEW
            after == null -> Status.DELETED
            before.headerTokens() != after.headerTokens() -> Status.CHANGED
            else -> Status.EXISTING
        }
        classes += ComparedClass(
            cls.qualifiedName!!, cls.containingClass?.qualifiedName, cls.name!!, cls.mapKind(), status,
            if (before != null && after != null) reasonsInChange(before, after) else emptyList(),
            hashOf(cls.headerTokens()),
        )
        members += compareMembers(before?.let(::membersOf).orEmpty(), after?.let(::membersOf).orEmpty())
    }
    for ((name, after) in newByName) add(oldByName[oldNameOf(name)], after)
    val matched = newByName.keys.map(::oldNameOf).toSet()
    for ((name, before) in oldByName) if (name !in matched) add(before, null)
    return Comparison(classes, members)
}

private fun PsiClass.nameInFile(): String = generateSequence(this) { it.containingClass }.map { it.name!! }.toList().reversed().joinToString(".")

/** The same in both versions even if the class was renamed or moved to another package. */
private fun JavaMember.key(): String =
    if (kind == MemberKind.CONSTRUCTOR && '(' in signature) "(" + signature.substringAfter('(') else id.substringAfter('#')

private fun compareMembers(old: List<JavaMember>, new: List<JavaMember>): List<ComparedMember> {
    val before = old.associateBy { it.key() }
    val after = new.associateBy { it.key() }
    val removed = old.filter { it.key() !in after }.toMutableList()

    val current = new.mapNotNull { member ->
        val previous = before[member.key()]
        when {
            previous != null -> {
                // A constructor takes the name of its class.
                val oldName = previous.signature.takeIf { member.kind == MemberKind.CONSTRUCTOR && it != member.signature }
                if (previous.tokens == member.tokens) null else ComparedMember(member, Status.CHANGED, oldName, reasonsInChange(previous, member))
            }
            else -> {
                val origin = removed.filter { isSameMethod(it, member) }.maxByOrNull { similarity(it.bodyTokens, member.bodyTokens) }
                if (origin == null) ComparedMember(member, Status.NEW)
                else {
                    removed -= origin
                    ComparedMember(member, Status.CHANGED, origin.signature, reasonsInChange(origin, member))
                }
            }
        }
    }
    val stillThere = new.flatMap { it.elements }.filterIsInstance<PsiMethod>().map { it.mapSignature() }.toSet()
    return current + removed.map { ComparedMember(it, Status.DELETED, reasons = reasonsForDeleted(it, replaced = it.signature in stillThere)) }
}

private fun isSameMethod(old: JavaMember, new: JavaMember): Boolean {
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
