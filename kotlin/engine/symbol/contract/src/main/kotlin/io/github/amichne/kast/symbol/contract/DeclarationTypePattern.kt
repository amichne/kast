package io.github.amichne.kast.symbol.contract

import io.github.amichne.kast.kernel.Refinement

enum class DeclarationTypePatternFailure {
    BLANK,
    TOO_LONG,
    TOO_DEEP,
    INVALID_SYNTAX,
}

/** An answer that proves neither a match nor a difference says why. */
enum class DeclarationMatch {
    MATCHES,
    DIFFERS,

    /** The compiler does not resolve a part. */
    UNPROVEN,

    /** The comparison of the type parameters reached its limit. */
    UNDECIDED;

    fun and(other: DeclarationMatch): DeclarationMatch =
        when (this) {
            MATCHES -> other
            DIFFERS -> DIFFERS
            UNPROVEN,
            UNDECIDED -> if (other == DIFFERS) DIFFERS else this
        }

    fun or(other: DeclarationMatch): DeclarationMatch =
        when (this) {
            MATCHES -> MATCHES
            DIFFERS -> other
            UNPROVEN,
            UNDECIDED -> if (other == MATCHES) MATCHES else this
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

/** What a name in type text names. A list declares its type parameters, so each other name is a class. */
sealed interface DeclarationTypeTarget {
    data class OfClass(val name: DeclarationClassName) : DeclarationTypeTarget

    data class OfTypeParameter(val name: String) : DeclarationTypeTarget

    data object Dynamic : DeclarationTypeTarget
}

/**
 * One exact type in Kotlin source notation with qualified names, such as `kotlin.collections.List<kotlin.String>?`.
 * `(A) -> B` names `kotlin.Function1<A, B>`. The text `!` matches only a Java type; a Java type also matches the same
 * text with `?` or with no mark.
 */
data class DeclarationTypePattern
internal constructor(
    val target: DeclarationTypeTarget,
    val arguments: List<DeclarationTypeArgumentPattern>,
    val nullability: DeclarationNullability,
) {
    internal fun matches(type: DeclarationType, pairs: DeclarationTypeParameterPairs): DeclarationMatch =
        when (type) {
            is DeclarationType.OfClass ->
                DeclarationMatch.of(target == DeclarationTypeTarget.OfClass(type.name) && admits(type.nullability))
                    .and(matchesArguments(type.arguments, pairs))
            is DeclarationType.OfTypeParameter ->
                pairs.match(target, type).and(DeclarationMatch.of(admits(type.nullability)))
            is DeclarationType.Between ->
                matches(type.lower.asPlatform(), pairs).or(matches(type.upper.asPlatform(), pairs))
            DeclarationType.Dynamic -> DeclarationMatch.of(target == DeclarationTypeTarget.Dynamic)
            DeclarationType.Unnamed -> DeclarationMatch.DIFFERS
            DeclarationType.Unresolved -> DeclarationMatch.UNPROVEN
        }

    /** Each class that the text names. The compiler makes function classes on demand, so no index holds them. */
    fun classNames(): Set<DeclarationClassName> = buildSet {
        when (target) {
            is DeclarationTypeTarget.OfClass -> if (!FUNCTION_CLASS.matches(target.name.value)) add(target.name)
            is DeclarationTypeTarget.OfTypeParameter,
            DeclarationTypeTarget.Dynamic -> Unit
        }
        for (argument in arguments) when (argument) {
            DeclarationTypeArgumentPattern.Star -> Unit
            is DeclarationTypeArgumentPattern.Projected -> addAll(argument.type.classNames())
        }
    }

    fun render(): String {
        val name =
            when (target) {
                is DeclarationTypeTarget.OfClass -> target.name.value
                is DeclarationTypeTarget.OfTypeParameter -> target.name
                DeclarationTypeTarget.Dynamic -> "dynamic"
            }
        val list = if (arguments.isEmpty()) "" else arguments.joinToString(", ", "<", ">") { it.render() }
        return "$name$list${nullability.suffix()}"
    }

    /** `Any?` admits each type, so it bounds nothing. */
    internal fun isNoBound(): Boolean =
        when (nullability) {
            DeclarationNullability.NULLABLE,
            DeclarationNullability.PLATFORM -> target is DeclarationTypeTarget.OfClass && target.name.value == ANY
            DeclarationNullability.NOT_NULL,
            DeclarationNullability.DEFINITELY_NOT_NULL -> false
        }

    /** Java separates `int` from `Integer`, which is `kotlin.Int!`, so text with no mark names the primitive only. */
    internal fun namesPrimitive(): Boolean =
        when (target) {
            is DeclarationTypeTarget.OfClass ->
                nullability == DeclarationNullability.NOT_NULL && target.name.value in JAVA_PRIMITIVES
            is DeclarationTypeTarget.OfTypeParameter,
            DeclarationTypeTarget.Dynamic -> false
        }

    private fun admits(actual: DeclarationNullability): Boolean =
        when (actual) {
            DeclarationNullability.PLATFORM -> nullability != DeclarationNullability.DEFINITELY_NOT_NULL
            DeclarationNullability.NOT_NULL,
            DeclarationNullability.NULLABLE,
            DeclarationNullability.DEFINITELY_NOT_NULL -> nullability == actual
        }

    private fun matchesArguments(
        actual: List<DeclarationTypeArgument>,
        pairs: DeclarationTypeParameterPairs,
    ): DeclarationMatch =
        if (arguments.size != actual.size) DeclarationMatch.DIFFERS
        else
            arguments.zip(actual).fold(DeclarationMatch.MATCHES) { match, (expected, argument) ->
                match.and(expected.matches(argument, pairs))
            }

    companion object {
        internal const val MAX_LENGTH = 4096
        internal const val MAX_NESTING = 64

        internal fun parse(raw: String): Refinement<DeclarationTypePattern, DeclarationTypePatternFailure> =
            parsed(raw) { type() }
    }
}

private fun DeclarationTypeArgumentPattern.matches(
    actual: DeclarationTypeArgument,
    pairs: DeclarationTypeParameterPairs,
): DeclarationMatch =
    when (this) {
        DeclarationTypeArgumentPattern.Star -> DeclarationMatch.of(actual == DeclarationTypeArgument.Star)
        is DeclarationTypeArgumentPattern.Projected ->
            when (actual) {
                DeclarationTypeArgument.Star -> DeclarationMatch.DIFFERS
                is DeclarationTypeArgument.Projected ->
                    DeclarationMatch.of(variance == actual.variance).and(type.matches(actual.type, pairs))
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
internal fun DeclarationType.asPlatform(): DeclarationType =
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

internal fun <Value> parsed(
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
