package dev.diffmap.flow

import dev.diffmap.analysis.CodeMember
import dev.diffmap.analysis.KotlinClass
import dev.diffmap.analysis.kotlinAnnotations
import dev.diffmap.analysis.texts
import dev.diffmap.model.ClassKind
import org.jetbrains.kotlin.psi.KtAnnotated
import org.jetbrains.kotlin.psi.KtAnnotationEntry
import org.jetbrains.kotlin.psi.KtNamedFunction

/** The mapping written on a function or class itself. */
internal fun KtAnnotated.kotlinWebMapping(): Mapping? {
    fun paths(from: KtAnnotationEntry) = (from.texts("value") + from.texts("path")).map(::clean).ifEmpty { listOf("") }
    for ((name, verb) in VERBS) kotlinAnnotations(setOf(name)).firstOrNull()?.let { return Mapping(verb, paths(it)) }
    val any = kotlinAnnotations(setOf(REQUEST_MAPPING)).firstOrNull() ?: return null
    return Mapping(any.texts("method").joinToString("/") { it.substringAfterLast('.') }.ifEmpty { null }, paths(any))
}

/** The same as [entryLabel], for Kotlin. */
internal fun kotlinEntryLabel(member: CodeMember): String? {
    val function = member.elements.first() as? KtNamedFunction ?: return null
    val owner = member.owner
    function.kotlinWebMapping()?.let { return it.label((owner as? KotlinClass)?.cls?.kotlinWebMapping()) }
    for ((kind, names) in LISTENERS) if (function.kotlinAnnotations(names).isNotEmpty()) return "$kind: ${owner.name}.${function.name}()"
    val runs = owner.kind == ClassKind.FILE || owner.kind == ClassKind.OBJECT && function.annotationEntries.any { it.shortName?.asString() == "JvmStatic" }
    val main = runs && function.name == "main" && function.receiverTypeReference == null &&
        (function.valueParameters.isEmpty() || function.valueParameters.singleOrNull()?.let { it.typeReference?.text == "Array<String>" || it.isVarArg && it.typeReference?.text == "String" } == true)
    return if (main) "main: ${(if (owner.name == "Companion") owner.parent else null)?.name ?: owner.name}" else null
}
