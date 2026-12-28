package io.github.amichne.kast.symbol.contract

import io.github.amichne.kast.kernel.Refinement

data class DeclarationParameterPattern(val type: DeclarationTypePattern, val arity: DeclarationParameterArity) {
    internal fun matches(parameter: DeclarationParameter, pairs: DeclarationTypeParameterPairs): DeclarationMatch =
        DeclarationMatch.of(arity == parameter.arity && !(type.namesPrimitive() && parameter.type.isBoxed()))
            .and(type.matches(parameter.type, pairs))

    fun render(): String = arity.prefix() + type.render()
}

/** The bounds in any order. A parameter without a bound has none; `kotlin.Any?` is the same statement. */
data class DeclarationTypeParameterPattern(val name: String, val bounds: List<DeclarationTypePattern>) {
    /** Each bound of one side needs a partner on the other, so a repeated bound does not hide a missing one. */
    internal fun matches(parameter: DeclarationTypeParameter, pairs: DeclarationTypeParameterPairs): DeclarationMatch =
        if (bounds.size != parameter.bounds.size) DeclarationMatch.DIFFERS
        else
            bounds
                .allMatch { expected -> parameter.bounds.anyMatch { expected.matches(it, pairs) } }
                .and(parameter.bounds.allMatch { actual -> bounds.anyMatch { it.matches(actual, pairs) } })
}

/** What the text says about type parameters. `<>` states that the function has none, and no `<...>` states nothing. */
sealed interface DeclarationTypeParametersPattern {
    data object Unstated : DeclarationTypeParametersPattern

    data class Stated(val declared: List<DeclarationTypeParameterPattern>) : DeclarationTypeParametersPattern
}

/**
 * Which type parameter of the function each one of the text stands for. The names and their order do not decide this,
 * so `<A, B>(B, A)` and `<K, V>(K, V)` are one list.
 */
internal class DeclarationTypeParameterPairs
private constructor(private val pairs: List<Pair<DeclarationTypeParameterPattern, DeclarationTypeParameter>>) {
    /** Unproven as long as neither side has a partner, because a later pair can join them. */
    fun match(target: DeclarationTypeTarget, type: DeclarationType.OfTypeParameter): DeclarationMatch =
        when (target) {
            is DeclarationTypeTarget.OfTypeParameter ->
                when {
                    pairs.any { (expected, actual) -> expected.name == target.name && actual.name == type.name } ->
                        DeclarationMatch.MATCHES
                    pairs.any { (expected, actual) -> expected.name == target.name || actual.name == type.name } ->
                        DeclarationMatch.DIFFERS
                    else -> DeclarationMatch.UNPROVEN
                }
            is DeclarationTypeTarget.OfClass,
            DeclarationTypeTarget.Dynamic -> DeclarationMatch.DIFFERS
        }

    fun matchBounds(): DeclarationMatch = pairs.allMatch { (expected, actual) -> expected.matches(actual, this) }

    fun with(expected: DeclarationTypeParameterPattern, actual: DeclarationTypeParameter) =
        DeclarationTypeParameterPairs(pairs + (expected to actual))

    fun isPaired(parameter: DeclarationTypeParameter): Boolean = pairs.any { (_, actual) -> actual == parameter }

    companion object {
        val NONE = DeclarationTypeParameterPairs(emptyList())
    }
}

/**
 * The value parameters of a function, in declaration order, such as `(kotlin.String, vararg kotlin.Int)`. `()` takes no
 * parameter. `<T : kotlin.Number>(T)` first declares each type parameter that the function declares or the list uses,
 * in any order, and a second bound repeats the name. `<>` selects a function without them. The receiver, the context
 * parameters and the result are not part of the list, so two overloads can have the same one.
 */
data class DeclarationParameterListPattern(
    val typeParameters: DeclarationTypeParametersPattern,
    val parameters: List<DeclarationParameterPattern>,
) {
    fun matches(function: DeclarationTypes.Function): DeclarationMatch =
        when (typeParameters) {
            DeclarationTypeParametersPattern.Unstated ->
                matchesParameters(function.parameters, DeclarationTypeParameterPairs.NONE)
            is DeclarationTypeParametersPattern.Stated ->
                if (typeParameters.declared.size != function.typeParameters.size) DeclarationMatch.DIFFERS
                else matchesPairing(function, typeParameters.declared, DeclarationTypeParameterPairs.NONE)
        }

    fun classNames(): Set<DeclarationClassName> =
        (bounds() + parameters.map { it.type }).flatMapTo(linkedSetOf()) { it.classNames() }

    /**
     * Pairs the first of the [open] type parameters with each one of the function that is free, until all have a
     * partner. A pair that contradicts the list or a bound ends its branch. A complete pairing is unproven only when a
     * type of the function does not resolve, and then no other pairing has a proof.
     */
    private fun matchesPairing(
        function: DeclarationTypes.Function,
        open: List<DeclarationTypeParameterPattern>,
        pairs: DeclarationTypeParameterPairs,
    ): DeclarationMatch {
        val match = matchesParameters(function.parameters, pairs).and(pairs.matchBounds())
        if (match == DeclarationMatch.DIFFERS || open.isEmpty()) return match
        val next = open.first()
        return function.typeParameters
            .asSequence()
            .filterNot(pairs::isPaired)
            .map { matchesPairing(function, open.drop(1), pairs.with(next, it)) }
            .firstOrNull { it != DeclarationMatch.DIFFERS } ?: DeclarationMatch.DIFFERS
    }

    private fun matchesParameters(
        actual: List<DeclarationParameter>,
        pairs: DeclarationTypeParameterPairs,
    ): DeclarationMatch =
        if (parameters.size != actual.size) DeclarationMatch.DIFFERS
        else parameters.zip(actual).allMatch { (expected, parameter) -> expected.matches(parameter, pairs) }

    private fun bounds(): List<DeclarationTypePattern> =
        when (typeParameters) {
            DeclarationTypeParametersPattern.Unstated -> emptyList()
            is DeclarationTypeParametersPattern.Stated -> typeParameters.declared.flatMap { it.bounds }
        }

    companion object {
        fun parse(raw: String): Refinement<DeclarationParameterListPattern, DeclarationTypePatternFailure> =
            parsed(raw) { parameterList() }
    }
}

private fun <Item> List<Item>.anyMatch(matches: (Item) -> DeclarationMatch): DeclarationMatch =
    fold(DeclarationMatch.DIFFERS) { match, item -> match.or(matches(item)) }

private fun <Item> List<Item>.allMatch(matches: (Item) -> DeclarationMatch): DeclarationMatch =
    fold(DeclarationMatch.MATCHES) { match, item -> match.and(matches(item)) }

private fun DeclarationType.isBoxed(): Boolean =
    when (this) {
        is DeclarationType.OfClass -> nullability == DeclarationNullability.PLATFORM
        is DeclarationType.OfTypeParameter,
        is DeclarationType.Between,
        DeclarationType.Dynamic,
        DeclarationType.Unnamed,
        DeclarationType.Unresolved -> false
    }
