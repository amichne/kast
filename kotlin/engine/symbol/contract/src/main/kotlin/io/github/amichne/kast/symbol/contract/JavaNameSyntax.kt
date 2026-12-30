package io.github.amichne.kast.symbol.contract

/**
 * Whether operator, loop or delegate syntax (`plus`, `get`, `invoke`, `componentN`, ...) can call a Java method with
 * this name. Kotlin accepts such a method as an operator without a modifier. But the syntax passes a least number of
 * arguments: `a[i]` cannot call `get()`, and `by a` cannot call `getValue()`.
 *
 * A method with more parameters than arguments stays possible. When a Java method overrides an extension or a `suspend`
 * function of Kotlin, its receiver and its continuation are Java parameters that no argument states.
 */
fun isKotlinConvention(name: String, limit: JavaArgumentLimit): Boolean =
    leastConventionArguments(name)?.let(limit::admits) == true

private fun JavaArgumentLimit.admits(arguments: Int): Boolean =
    when (this) {
        is JavaArgumentLimit.AtMost -> arguments <= parameters
        JavaArgumentLimit.None -> true
    }

/**
 * Every `getS` or `setS` that Kotlin reads as the property [name]. Kotlin decapitalizes `S` smartly, so `getURL` reads
 * as `url` and `getURLConnection` as `urlConnection`. An `isS` accessor keeps its own name and is accessor-shaped
 * already. A name that starts with an upper-case letter is never a synthetic property name.
 */
fun accessorsNamedAsProperty(name: String): List<String> {
    if (name.isEmpty() || !name[0].isLowerCase()) return emptyList()
    val suffixes =
        (1..name.length)
            .map { length -> name.take(length).uppercase() + name.drop(length) }
            .filter { it.decapitalizeSmart() == name }
            .distinct()
    return suffixes.flatMap { listOf("get$it", "set$it") }
}

/** Kotlin's synthetic property name rule: lower the leading upper-case run, except a last capital before lower case. */
private fun String.decapitalizeSmart(): String {
    if (isEmpty() || !this[0].isUpperCase()) return this
    if (length == 1 || !this[1].isUpperCase()) return this[0].lowercaseChar() + substring(1)
    val run = indexOfFirst { !it.isUpperCase() }.let { if (it < 0) length else it }
    if (run == length) return lowercase()
    return substring(0, run - 1).lowercase() + substring(run - 1)
}

private val COMPONENT_NAME = Regex("component[1-9][0-9]*")

/** The arguments that the syntax of a convention passes at least, or null for a name that no syntax calls. */
private fun leastConventionArguments(name: String): Int? =
    LEAST_CONVENTION_ARGUMENTS[name] ?: 0.takeIf { COMPONENT_NAME.matches(name) }

private val LEAST_CONVENTION_ARGUMENTS =
    mapOf(
        "plus" to 1,
        "minus" to 1,
        "times" to 1,
        "div" to 1,
        "rem" to 1,
        "mod" to 1,
        "rangeTo" to 1,
        "rangeUntil" to 1,
        "unaryPlus" to 0,
        "unaryMinus" to 0,
        "not" to 0,
        "inc" to 0,
        "dec" to 0,
        "contains" to 1,
        "get" to 1,
        // An index and the written value.
        "set" to 2,
        "invoke" to 0,
        "compareTo" to 1,
        "equals" to 1,
        "iterator" to 0,
        "next" to 0,
        "hasNext" to 0,
        "plusAssign" to 1,
        "minusAssign" to 1,
        "timesAssign" to 1,
        "divAssign" to 1,
        "remAssign" to 1,
        "modAssign" to 1,
        // The object that has the property, and the property.
        "getValue" to 2,
        "provideDelegate" to 2,
        "setValue" to 3,
    )
