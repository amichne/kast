package buildrulesprobe

interface Refinement<out T, out E>

fun <T> Refinement<T, *>.valueOrNull(): T? = null
