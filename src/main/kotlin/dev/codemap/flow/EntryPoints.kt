package dev.codemap.flow

import com.intellij.psi.PsiAnnotation
import com.intellij.psi.PsiMethod
import com.intellij.psi.PsiModifierListOwner
import dev.codemap.analysis.annotations
import dev.codemap.analysis.texts

private const val WEB = "org.springframework.web.bind.annotation"
internal val VERBS = listOf("Get", "Post", "Put", "Delete", "Patch").associate { "$WEB.${it}Mapping" to it.uppercase() }
internal const val REQUEST_MAPPING = "$WEB.RequestMapping"

internal val LISTENERS = linkedMapOf(
    "Scheduled" to setOf("org.springframework.scheduling.annotation.Scheduled", "org.springframework.scheduling.annotation.Schedules"),
    "Event" to setOf("org.springframework.context.event.EventListener", "org.springframework.transaction.event.TransactionalEventListener"),
    "Message" to setOf(
        "org.springframework.kafka.annotation.KafkaListener", "org.springframework.amqp.rabbit.annotation.RabbitListener",
        "org.springframework.jms.annotation.JmsListener", "org.springframework.messaging.handler.annotation.MessageMapping",
        "io.awspring.cloud.sqs.annotation.SqsListener",
    ),
)

/** A web mapping. [verb] is null when every method is accepted. */
internal data class Mapping(val verb: String?, val paths: List<String>) {
    /** With the paths of the class [around] it in front. */
    fun label(around: Mapping?): String {
        val full = (around?.paths ?: listOf("")).flatMap { a -> paths.map { b -> (a + b).ifEmpty { "/" } } }
        return "${verb ?: "Any method"} ${full.joinToString(", ")}"
    }
}

/** The mapping written on a method or class itself. */
internal fun PsiModifierListOwner.webMapping(): Mapping? {
    fun paths(from: PsiAnnotation) = (from.texts("value") + from.texts("path")).map(::clean).ifEmpty { listOf("") }
    for ((name, verb) in VERBS) annotations(setOf(name)).firstOrNull()?.let { return Mapping(verb, paths(it)) }
    val any = annotations(setOf(REQUEST_MAPPING)).firstOrNull() ?: return null
    return Mapping(any.texts("method").joinToString("/") { it.substringAfterLast('.') }.ifEmpty { null }, paths(any))
}

internal fun clean(path: String) = path.trim('/').let { if (it.isEmpty()) "" else "/$it" }

/** What a flow that starts at this method is called. Null when nothing outside the code starts it. */
internal fun entryLabel(method: PsiMethod): String? {
    val cls = method.containingClass ?: return null
    method.webMapping()?.let { return it.label(cls.webMapping()) }
    for ((kind, names) in LISTENERS) if (method.annotations(names).isNotEmpty()) return "$kind: ${cls.name}.${method.name}()"
    val main = method.name == "main" && method.hasModifierProperty("static") && method.hasModifierProperty("public") &&
        method.parameterList.parameters.singleOrNull()?.type?.presentableText in setOf("String[]", "String...")
    return if (main) "main: ${cls.name}" else null
}
