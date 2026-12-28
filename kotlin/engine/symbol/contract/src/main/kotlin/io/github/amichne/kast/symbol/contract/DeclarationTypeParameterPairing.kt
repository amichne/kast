package io.github.amichne.kast.symbol.contract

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
 * Looks for one pairing of the type parameters of a text with those of the [function] that [list] and each bound admit.
 *
 * The search does not try every order. It continues with the type parameter that has the fewest possible partners, so
 * one without a partner ends a branch at once. Of the partners that the function does not tell apart it tries only one.
 * Bounds that name other type parameters can still need many attempts, so [MAX_COMPARISONS] ends the search.
 */
internal class DeclarationTypeParameterPairing(
    private val function: DeclarationTypes.Function,
    private val list: (DeclarationTypeParameterPairs) -> DeclarationMatch,
) {
    fun match(declared: List<DeclarationTypeParameterPattern>): DeclarationMatch =
        search(declared, DeclarationTypeParameterPairs.NONE, MAX_COMPARISONS).match

    private fun search(
        open: List<DeclarationTypeParameterPattern>,
        pairs: DeclarationTypeParameterPairs,
        comparisons: Int,
    ): Progress {
        val match = admits(pairs)
        if (match == DeclarationMatch.DIFFERS || open.isEmpty()) return Progress(match, comparisons)
        val free = distinctPartners(pairs)
        val left = comparisons - open.size * free.size
        if (left < 0) return Progress(DeclarationMatch.UNDECIDED, 0)
        val (expected, possible) =
            open
                .map { expected -> expected to free.map { pairs.with(expected, it) }.filter(::isPossible) }
                .minBy { (_, possible) -> possible.size }
        return possible.fold(Progress(DeclarationMatch.DIFFERS, left)) { progress, next ->
            if (progress.match == DeclarationMatch.MATCHES) progress
            else progress.or(search(open - expected, next, progress.comparisons))
        }
    }

    private fun admits(pairs: DeclarationTypeParameterPairs): DeclarationMatch = list(pairs).and(pairs.matchBounds())

    private fun isPossible(pairs: DeclarationTypeParameterPairs): Boolean = admits(pairs) != DeclarationMatch.DIFFERS

    private fun distinctPartners(pairs: DeclarationTypeParameterPairs): List<DeclarationTypeParameter> =
        function.typeParameters.filterNot(pairs::isPaired).fold(emptyList()) { distinct, parameter ->
            if (distinct.any { areInterchangeable(it, parameter) }) distinct else distinct + parameter
        }

    /** The function stays the same when the two exchange their names, so both give the same answer. */
    private fun areInterchangeable(one: DeclarationTypeParameter, other: DeclarationTypeParameter): Boolean {
        val exchange = NameExchange(one.name, other.name)
        return exchange.of(one) == other &&
            exchange.of(other) == one &&
            function.typeParameters.all { it == one || it == other || exchange.of(it) == it } &&
            function.parameters.all { exchange.of(it.type) == it.type }
    }

    /** The answer so far and how many comparisons are left. */
    private data class Progress(val match: DeclarationMatch, val comparisons: Int) {
        fun or(later: Progress) = Progress(match.or(later.match), later.comparisons)
    }

    private companion object {
        /** Enough for 38 type parameters when each comparison finds its partner at the first attempt. */
        const val MAX_COMPARISONS = 20_000
    }
}

private class NameExchange(private val one: String, private val other: String) {
    fun of(parameter: DeclarationTypeParameter): DeclarationTypeParameter =
        DeclarationTypeParameter.of(of(parameter.name), parameter.bounds.map(::of))

    fun of(type: DeclarationType): DeclarationType =
        when (type) {
            is DeclarationType.OfClass -> type.copy(arguments = type.arguments.map(::of))
            is DeclarationType.OfTypeParameter -> type.copy(name = of(type.name))
            is DeclarationType.Between -> DeclarationType.Between(lower = of(type.lower), upper = of(type.upper))
            DeclarationType.Dynamic,
            DeclarationType.Unnamed,
            DeclarationType.Unresolved -> type
        }

    private fun of(argument: DeclarationTypeArgument): DeclarationTypeArgument =
        when (argument) {
            DeclarationTypeArgument.Star -> argument
            is DeclarationTypeArgument.Projected -> argument.copy(type = of(argument.type))
        }

    private fun of(name: String): String =
        when (name) {
            one -> other
            other -> one
            else -> name
        }
}
