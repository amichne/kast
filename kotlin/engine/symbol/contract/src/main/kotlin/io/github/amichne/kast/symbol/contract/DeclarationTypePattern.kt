package io.github.amichne.kast.symbol.contract

import io.github.amichne.kast.kernel.Refinement

enum class DeclarationTypePatternFailure {
    BLANK,
    TOO_LONG,
    TOO_DEEP,
    INVALID_SYNTAX,
}

/** Three-valued answer: a part that the compiler does not resolve proves neither a match nor a difference. */
enum class DeclarationMatch {
    MATCHES,
    DIFFERS,
    UNPROVEN;

    fun and(other: DeclarationMatch): DeclarationMatch =
        when (this) {
            MATCHES -> other
            DIFFERS -> DIFFERS
            UNPROVEN -> if (other == DIFFERS) DIFFERS else UNPROVEN
        }

    fun or(other: DeclarationMatch): DeclarationMatch =
        when (this) {
            MATCHES -> MATCHES
            DIFFERS -> other
            UNPROVEN -> if (other == MATCHES) MATCHES else UNPROVEN
        }

    companion object {
        fun of(matches: Boolean): DeclarationMatch = if (matches) MATCHES else DIFFERS
    }
}

sealed interface DeclarationTypeArgumentPattern {
    data object Star : DeclarationTypeArgumentPattern

    data class Projected(val variance: DeclarationVariance, val type: DeclarationTypePattern) :
        DeclarationTypeArgumentPattern
}

/**
 * One exact type in Kotlin source notation with qualified names, such as `kotlin.collections.List<kotlin.String>?`.
 * `(A) -> B` names `kotlin.Function1<A, B>`. A name of one segment also names a type parameter. The text `!` matches
 * only a Java type; a Java type also matches the same text with `?` or with no mark.
 */
data class DeclarationTypePattern
internal constructor(
    val name: DeclarationClassName,
    val arguments: List<DeclarationTypeArgumentPattern>,
    val nullability: DeclarationNullability,
) {
    fun matches(type: DeclarationType): DeclarationMatch =
        when (type) {
            is DeclarationType.OfClass ->
                DeclarationMatch.of(name == type.name && admits(type.nullability)).and(matchesArguments(type.arguments))
            is DeclarationType.OfTypeParameter ->
                DeclarationMatch.of(name.value == type.name && arguments.isEmpty() && admits(type.nullability))
            is DeclarationType.Between -> matches(type.lower.asPlatform()).or(matches(type.upper.asPlatform()))
            DeclarationType.Dynamic -> DeclarationMatch.of(name.value == "dynamic" && arguments.isEmpty())
            DeclarationType.Unnamed -> DeclarationMatch.DIFFERS
            DeclarationType.Unresolved -> DeclarationMatch.UNPROVEN
        }

    /** Each class that the text names. The compiler makes function classes on demand, so no index holds them. */
    fun classNames(): Set<DeclarationClassName> = buildSet {
        if ('.' in name.value && !FUNCTION_CLASS.matches(name.value)) add(name)
        for (argument in arguments) when (argument) {
            DeclarationTypeArgumentPattern.Star -> Unit
            is DeclarationTypeArgumentPattern.Projected -> addAll(argument.type.classNames())
        }
    }

    fun render(): String {
        val list = if (arguments.isEmpty()) "" else arguments.joinToString(", ", "<", ">") { it.render() }
        return "${name.value}$list${nullability.suffix()}"
    }

    private fun admits(actual: DeclarationNullability): Boolean =
        when (actual) {
            DeclarationNullability.PLATFORM -> nullability != DeclarationNullability.DEFINITELY_NOT_NULL
            DeclarationNullability.NOT_NULL,
            DeclarationNullability.NULLABLE,
            DeclarationNullability.DEFINITELY_NOT_NULL -> nullability == actual
        }

    private fun matchesArguments(actual: List<DeclarationTypeArgument>): DeclarationMatch =
        if (arguments.size != actual.size) DeclarationMatch.DIFFERS
        else
            arguments.zip(actual).fold(DeclarationMatch.MATCHES) { match, (expected, argument) ->
                match.and(expected.matches(argument))
            }

    companion object {
        internal const val MAX_LENGTH = 4096
        internal const val MAX_NESTING = 64

        fun parse(raw: String): Refinement<DeclarationTypePattern, DeclarationTypePatternFailure> =
            parsed(raw) { type() }
    }
}

/** One value parameter of an exact overload. */
data class DeclarationParameterPattern(val type: DeclarationTypePattern, val arity: DeclarationParameterArity) {
    fun matches(parameter: DeclarationParameter): DeclarationMatch =
        DeclarationMatch.of(arity == parameter.arity).and(type.matches(parameter.type))

    fun render(): String = arity.prefix() + type.render()

    companion object {
        /** A whole list in declaration order, such as `(kotlin.String, vararg kotlin.Int)`. `()` takes no parameter. */
        fun parseList(raw: String): Refinement<List<DeclarationParameterPattern>, DeclarationTypePatternFailure> =
            parsed(raw) { parameters() }
    }
}

private fun DeclarationTypeArgumentPattern.matches(actual: DeclarationTypeArgument): DeclarationMatch =
    when (this) {
        DeclarationTypeArgumentPattern.Star -> DeclarationMatch.of(actual == DeclarationTypeArgument.Star)
        is DeclarationTypeArgumentPattern.Projected ->
            when (actual) {
                DeclarationTypeArgument.Star -> DeclarationMatch.DIFFERS
                is DeclarationTypeArgument.Projected ->
                    DeclarationMatch.of(variance == actual.variance).and(type.matches(actual.type))
            }
    }

private fun DeclarationTypeArgumentPattern.render(): String =
    when (this) {
        DeclarationTypeArgumentPattern.Star -> "*"
        is DeclarationTypeArgumentPattern.Projected ->
            when (variance) {
                DeclarationVariance.INVARIANT -> type.render()
                DeclarationVariance.IN -> "in ${type.render()}"
                DeclarationVariance.OUT -> "out ${type.render()}"
            }
    }

/** A bound of a Java range has the null state of the range, not its own. */
private fun DeclarationType.asPlatform(): DeclarationType =
    when (this) {
        is DeclarationType.OfClass -> copy(nullability = DeclarationNullability.PLATFORM)
        is DeclarationType.OfTypeParameter -> copy(nullability = DeclarationNullability.PLATFORM)
        is DeclarationType.Between,
        DeclarationType.Dynamic,
        DeclarationType.Unnamed,
        DeclarationType.Unresolved -> this
    }

private val FUNCTION_CLASS =
    Regex("kotlin\\.(Function|coroutines\\.SuspendFunction|reflect\\.K(Suspend)?Function)[0-9]+")

private fun <Value> parsed(
    raw: String,
    rule: DeclarationTypeParser.() -> Parsed<Value>,
): Refinement<Value, DeclarationTypePatternFailure> =
    when {
        raw.isBlank() -> Refinement.Rejected(DeclarationTypePatternFailure.BLANK)
        raw.length > DeclarationTypePattern.MAX_LENGTH -> Refinement.Rejected(DeclarationTypePatternFailure.TOO_LONG)
        else ->
            when (val tokens = tokens(raw)) {
                is Parsed.Invalid -> Refinement.Rejected(DeclarationTypePatternFailure.INVALID_SYNTAX)
                is Parsed.Value ->
                    if (tokens.value.nesting() > DeclarationTypePattern.MAX_NESTING)
                        Refinement.Rejected(DeclarationTypePatternFailure.TOO_DEEP)
                    else DeclarationTypeParser(tokens.value).whole(rule)
            }
    }
