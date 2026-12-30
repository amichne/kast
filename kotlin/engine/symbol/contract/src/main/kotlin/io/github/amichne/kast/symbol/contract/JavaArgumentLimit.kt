package io.github.amichne.kast.symbol.contract

/** How many arguments a call can pass to a Java method. */
sealed interface JavaArgumentLimit {
    data class AtMost(val parameters: Int) : JavaArgumentLimit

    /** The last parameter is `T...`. */
    data object None : JavaArgumentLimit
}
