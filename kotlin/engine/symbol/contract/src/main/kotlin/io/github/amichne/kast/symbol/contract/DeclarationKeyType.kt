package io.github.amichne.kast.symbol.contract

private const val ALIAS_START = '{'
private const val ALIAS_END = '}'
private const val ANNOTATION_START = "@R|"
private const val ANNOTATION_NAME_END = '|'

/**
 * The part of a type that tells one overload from another.
 *
 * The compiler also states how the source spells the type: `{demo/Id=}kotlin/String` names the alias, and
 * `@R|kotlin/ParameterName|(name=String(index))kotlin/Int` names a lambda parameter. Neither takes part in overload
 * resolution, so a change to one of them keeps the key. Text that does not close stays as it is.
 */
internal fun CanonicalCompilerType.keyText(): String = buildString {
    var position = 0
    while (position < value.length) {
        val next = value.spellingEnd(position)
        if (next == position) append(value[position++]) else position = next
    }
}

/** The offset after an alias or an annotation that starts at [start], or [start] when neither does. */
private fun String.spellingEnd(start: Int): Int =
    when {
        this[start] == ALIAS_START -> balancedEnd(start, ALIAS_START, ALIAS_END)
        startsWith(ANNOTATION_START, start) -> {
            val name = indexOf(ANNOTATION_NAME_END, start + ANNOTATION_START.length)
            if (name >= 0 && getOrNull(name + 1) == '(')
                balancedEnd(name + 1, '(', ')').takeIf { it > name + 1 } ?: start
            else start
        }
        else -> start
    }

/** The offset after the delimiter that closes the one at [start], or [start] when nothing closes it. */
private fun String.balancedEnd(start: Int, open: Char, close: Char): Int {
    var depth = 0
    for (position in start until length) {
        if (this[position] == open) depth++
        if (this[position] == close && --depth == 0) return position + 1
    }
    return start
}
