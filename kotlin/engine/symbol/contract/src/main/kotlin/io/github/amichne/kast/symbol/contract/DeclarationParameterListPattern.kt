package io.github.amichne.kast.symbol.contract

import io.github.amichne.kast.kernel.Refinement

data class DeclarationParameterPattern(val type: DeclarationTypePattern, val arity: DeclarationParameterArity) {
    internal fun matches(parameter: DeclarationParameter, names: DeclarationTypeParameterNames): DeclarationMatch =
        DeclarationMatch.of(arity == parameter.arity && !(type.namesPrimitive() && parameter.type.isBoxed()))
            .and(type.matches(parameter.type, names))

    fun render(): String = arity.prefix() + type.render()
}

/** The bounds in any order. A parameter without a bound has none; `kotlin.Any?` is the same statement. */
data class DeclarationTypeParameterPattern(val name: String, val bounds: List<DeclarationTypePattern>) {
    /** Each bound of one side needs a partner on the other, so a repeated bound does not hide a missing one. */
    internal fun matches(parameter: DeclarationTypeParameter, names: DeclarationTypeParameterNames): DeclarationMatch =
        if (bounds.size != parameter.bounds.size) DeclarationMatch.DIFFERS
        else
            bounds
                .allMatch { expected -> parameter.bounds.anyMatch { expected.matches(it, names) } }
                .and(parameter.bounds.allMatch { actual -> bounds.anyMatch { it.matches(actual, names) } })
}

/** What the text says about type parameters. `<>` states that the function has none, and no `<...>` states nothing. */
sealed interface DeclarationTypeParametersPattern {
    data object Unstated : DeclarationTypeParametersPattern

    data class Stated(val declared: List<DeclarationTypeParameterPattern>) : DeclarationTypeParametersPattern
}

/**
 * The type parameters of the text and of the function that have the same place. The place identifies a type parameter
 * and its name does not, so `<U>(U)` and `<T>(T)` are one list.
 */
internal class DeclarationTypeParameterNames(
    expected: List<DeclarationTypeParameterPattern>,
    actual: List<DeclarationTypeParameter>,
) {
    private val pairs: List<Pair<DeclarationTypeTarget, String>> =
        expected.zip(actual) { pattern, parameter ->
            DeclarationTypeTarget.OfTypeParameter(pattern.name) to parameter.name
        }

    fun samePlace(target: DeclarationTypeTarget, type: DeclarationType.OfTypeParameter): Boolean =
        pairs.any { (expected, actual) ->
            expected == target && actual == type.name
        }

    companion object {
        /** Text that declares no type parameter names none, so each type parameter of the function differs. */
        val NONE = DeclarationTypeParameterNames(emptyList(), emptyList())
    }
}

/**
 * The value parameters of a function, in declaration order, such as `(kotlin.String, vararg kotlin.Int)`. `()` takes no
 * parameter. `<T : kotlin.Number>(T)` first declares each type parameter that the function declares or the list uses,
 * in the order of the declaration, and a second bound repeats the name. `<>` selects a function without them. The
 * receiver, the context parameters and the result are not part of the list, so two overloads can have the same one.
 */
data class DeclarationParameterListPattern(
    val typeParameters: DeclarationTypeParametersPattern,
    val parameters: List<DeclarationParameterPattern>,
) {
    fun matches(function: DeclarationTypes.Function): DeclarationMatch =
        when (typeParameters) {
            DeclarationTypeParametersPattern.Unstated ->
                matchesParameters(function.parameters, DeclarationTypeParameterNames.NONE)
            is DeclarationTypeParametersPattern.Stated -> matchesAll(typeParameters.declared, function)
        }

    fun classNames(): Set<DeclarationClassName> =
        (bounds() + parameters.map { it.type }).flatMapTo(linkedSetOf()) { it.classNames() }

    private fun matchesAll(
        declared: List<DeclarationTypeParameterPattern>,
        function: DeclarationTypes.Function,
    ): DeclarationMatch {
        if (declared.size != function.typeParameters.size) return DeclarationMatch.DIFFERS
        val names = DeclarationTypeParameterNames(declared, function.typeParameters)
        return declared
            .zip(function.typeParameters)
            .allMatch { (expected, actual) -> expected.matches(actual, names) }
            .and(matchesParameters(function.parameters, names))
    }

    private fun matchesParameters(
        actual: List<DeclarationParameter>,
        names: DeclarationTypeParameterNames,
    ): DeclarationMatch =
        if (parameters.size != actual.size) DeclarationMatch.DIFFERS
        else parameters.zip(actual).allMatch { (expected, parameter) -> expected.matches(parameter, names) }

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
