package bakery.common

private const val CENTS = 100

fun Long.euros(): String = if (this < CENTS) "$this cents" else "${this / CENTS} euros"

fun String.slug(): String = lowercase().replace(' ', '-')
