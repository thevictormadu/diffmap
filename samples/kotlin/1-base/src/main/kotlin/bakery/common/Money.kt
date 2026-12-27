package bakery.common

private const val CENTS = 100

fun Long.euros(): String = "${this / CENTS} euros"

fun String.slug(): String = lowercase().replace(' ', '-')
