package io.github.amichne.kast.symbol.contract

import io.github.amichne.kast.kernel.Refinement

data class DeclarationParameterPattern(val type: DeclarationTypePattern, val arity: DeclarationParameterArity) {
    fun matches(parameter: DeclarationParameter): DeclarationMatch =
        DeclarationMatch.of(arity == parameter.arity && !(type.namesPrimitive() && parameter.type.isBoxed()))
            .and(type.matches(parameter.type))

    fun render(): String = arity.prefix() + type.render()
}

/** The bounds in any order. A parameter without a bound has none; `kotlin.Any?` is the same statement. */
data class DeclarationTypeParameterPattern(val name: String, val bounds: List<DeclarationTypePattern>) {
    fun matches(parameter: DeclarationTypeParameter): DeclarationMatch =
        if (name != parameter.name || bounds.size != parameter.bounds.size) DeclarationMatch.DIFFERS
        else
            bounds.fold(DeclarationMatch.MATCHES) { match, expected ->
                match.and(parameter.bounds.anyMatch { expected.matches(it) })
            }
}

/**
 * The value parameters of a function, in declaration order, such as `(kotlin.String, vararg kotlin.Int)`. `()` takes no
 * parameter. `<T : kotlin.Number>(T)` first declares each type parameter that the function declares or the list uses,
 * and a second bound repeats the name. Text without that part compares no type parameter. The receiver, the context
 * parameters and the result are not part of the list, so two overloads can have the same one.
 */
data class DeclarationParameterListPattern(
    val typeParameters: List<DeclarationTypeParameterPattern>,
    val parameters: List<DeclarationParameterPattern>,
) {
    fun matches(function: DeclarationTypes.Function): DeclarationMatch =
        if (parameters.size != function.parameters.size) DeclarationMatch.DIFFERS
        else
            parameters.zip(function.parameters).fold(matchesTypeParameters(function.typeParameters)) {
                match,
                (expected, actual) ->
                match.and(expected.matches(actual))
            }

    fun classNames(): Set<DeclarationClassName> =
        (typeParameters.flatMap { it.bounds } + parameters.map { it.type }).flatMapTo(linkedSetOf()) { it.classNames() }

    private fun matchesTypeParameters(actual: List<DeclarationTypeParameter>): DeclarationMatch =
        when {
            typeParameters.isEmpty() -> DeclarationMatch.MATCHES
            typeParameters.size != actual.size -> DeclarationMatch.DIFFERS
            else ->
                typeParameters.fold(DeclarationMatch.MATCHES) { match, expected ->
                    match.and(actual.anyMatch { expected.matches(it) })
                }
        }

    companion object {
        fun parse(raw: String): Refinement<DeclarationParameterListPattern, DeclarationTypePatternFailure> =
            parsed(raw) { parameterList() }
    }
}

private fun <Item> List<Item>.anyMatch(matches: (Item) -> DeclarationMatch): DeclarationMatch =
    fold(DeclarationMatch.DIFFERS) { match, item -> match.or(matches(item)) }

private fun DeclarationType.isBoxed(): Boolean =
    when (this) {
        is DeclarationType.OfClass -> nullability == DeclarationNullability.PLATFORM
        is DeclarationType.OfTypeParameter,
        is DeclarationType.Between,
        DeclarationType.Dynamic,
        DeclarationType.Unnamed,
        DeclarationType.Unresolved -> false
    }
