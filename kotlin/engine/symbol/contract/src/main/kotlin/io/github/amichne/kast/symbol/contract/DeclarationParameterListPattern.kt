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
                else
                    DeclarationTypeParameterPairing(function) { matchesParameters(function.parameters, it) }
                        .match(typeParameters.declared)
        }

    fun classNames(): Set<DeclarationClassName> =
        (bounds() + parameters.map { it.type }).flatMapTo(linkedSetOf()) { it.classNames() }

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

internal fun <Item> List<Item>.allMatch(matches: (Item) -> DeclarationMatch): DeclarationMatch =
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
