package io.github.amichne.kast.symbol.contract

private val dimensions = Regex("""(\[])+$""")

/**
 * Reads the parameters of one Java method. The text holds no space.
 *
 * ```
 * parameters = "(" [type {"," type}] ")"
 * type       = name {"." name} {"[]"}
 * name       = a Java identifier
 * ```
 *
 * A type has no type arguments, a type parameter is its first bound, and `String...` is `java.lang.String[]`.
 */
internal object JavaParameterSyntax {
    fun admits(text: String): Boolean =
        when {
            !text.startsWith('(') || !text.endsWith(')') -> false
            text == "()" -> true
            else -> text.substring(1, text.length - 1).split(',').all(::isType)
        }

    private fun isType(text: String): Boolean = text.replace(dimensions, "").split('.').all(::isNameSegment)
}
