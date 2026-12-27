package dev.codemap.flow

// Shared by every language, so nothing here may need the plugin of one.

/** A web mapping. [verb] is null when every method is accepted. */
internal data class Mapping(val verb: String?, val paths: List<String>) {
    /** With the paths of the class [around] it in front. */
    fun label(around: Mapping?): String {
        val full = (around?.paths ?: listOf("")).flatMap { a -> paths.map { b -> (a + b).ifEmpty { "/" } } }
        return "${verb ?: "Any method"} ${full.joinToString(", ")}"
    }
}

internal fun clean(path: String) = path.trim('/').let { if (it.isEmpty()) "" else "/$it" }
