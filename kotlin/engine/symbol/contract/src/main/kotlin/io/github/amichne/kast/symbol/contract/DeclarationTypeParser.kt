package io.github.amichne.kast.symbol.contract

import io.github.amichne.kast.kernel.Refinement

internal sealed interface Parsed<out Result> {
    data class Value<Result>(val value: Result) : Parsed<Result>

    data object Invalid : Parsed<Nothing>
}

internal inline fun <First, Next> Parsed<First>.then(next: (First) -> Parsed<Next>): Parsed<Next> =
    when (this) {
        is Parsed.Value -> next(value)
        Parsed.Invalid -> Parsed.Invalid
    }

internal sealed interface TypeToken {
    data class Name(val text: String) : TypeToken

    enum class Mark(val text: String) : TypeToken {
        ARROW("->"),
        OPEN("("),
        CLOSE(")"),
        LESS("<"),
        GREATER(">"),
        COMMA(","),
        STAR("*"),
        NULLABLE("?"),
        PLATFORM("!"),
        AND("&"),
        DOT("."),
    }

    data object End : TypeToken
}

/** Splits the text into qualified names and marks. White space only separates two names. */
internal fun tokens(raw: String): Parsed<List<TypeToken>> {
    val result = mutableListOf<TypeToken>()
    var index = 0
    while (index < raw.length) {
        val start = index
        when {
            raw[index].isWhitespace() -> index += 1
            raw[index].isNameStart() -> {
                index = raw.qualifiedNameEnd(index)
                result += TypeToken.Name(raw.substring(start, index))
            }
            else -> {
                val mark =
                    TypeToken.Mark.entries.firstOrNull { raw.startsWith(it.text, start) } ?: return Parsed.Invalid
                index += mark.text.length
                result += mark
            }
        }
    }
    return Parsed.Value(result)
}

/** A separator belongs to the name only before one more segment, so `A.(B) -> C` keeps its receiver mark. */
private fun String.qualifiedNameEnd(start: Int): Int {
    var end = start
    while (end < length) {
        val separates = this[end] == '.' || this[end] == '/'
        if (separates && !(end + 1 < length && this[end + 1].isNameStart())) return end
        if (!separates && !this[end].isNamePart()) return end
        end += 1
    }
    return end
}

/** The deepest nesting of parentheses and type arguments. */
internal fun List<TypeToken>.nesting(): Int {
    var depth = 0
    return maxOfOrNull { token ->
        depth +=
            when (token) {
                TypeToken.Mark.OPEN,
                TypeToken.Mark.LESS -> 1
                TypeToken.Mark.CLOSE,
                TypeToken.Mark.GREATER -> -1
                is TypeToken.Name,
                TypeToken.Mark.ARROW,
                TypeToken.Mark.COMMA,
                TypeToken.Mark.STAR,
                TypeToken.Mark.NULLABLE,
                TypeToken.Mark.PLATFORM,
                TypeToken.Mark.AND,
                TypeToken.Mark.DOT,
                TypeToken.End -> 0
            }
        depth
    } ?: 0
}

/** Recursive descent. The limits on the length and the nesting of the text bound the recursion. */
internal class DeclarationTypeParser(private val tokens: List<TypeToken>) {
    private var position = 0

    fun <Value> whole(
        rule: DeclarationTypeParser.() -> Parsed<Value>
    ): Refinement<Value, DeclarationTypePatternFailure> {
        val result = rule()
        return if (result is Parsed.Value && peek() == TypeToken.End) Refinement.Refined(result.value)
        else Refinement.Rejected(DeclarationTypePatternFailure.INVALID_SYNTAX)
    }

    fun parameters(): Parsed<List<DeclarationParameterPattern>> =
        when {
            !accept(TypeToken.Mark.OPEN) -> Parsed.Invalid
            accept(TypeToken.Mark.CLOSE) -> Parsed.Value(emptyList())
            else ->
                separated { parameter() }
                    .then { if (accept(TypeToken.Mark.CLOSE)) Parsed.Value(it) else Parsed.Invalid }
        }

    private fun parameter(): Parsed<DeclarationParameterPattern> {
        val arity = if (acceptWord("vararg")) DeclarationParameterArity.VARARG else DeclarationParameterArity.SINGLE
        return type().then { Parsed.Value(DeclarationParameterPattern(it, arity)) }
    }

    fun type(): Parsed<DeclarationTypePattern> {
        val base = if (acceptWord("suspend")) functionType(SUSPEND_FUNCTION) else plainType()
        return base.then { nullability(it) }
    }

    private fun plainType(): Parsed<DeclarationTypePattern> =
        if (accept(TypeToken.Mark.OPEN)) parenthesized(FUNCTION)
        else named().then { nullability(it) }.then { receiverFunction(it, FUNCTION) }

    private fun functionType(family: String): Parsed<DeclarationTypePattern> =
        if (accept(TypeToken.Mark.OPEN)) functionAfterOpen(emptyList(), family)
        else
            named()
                .then { nullability(it) }
                .then { receiver ->
                    if (accept(TypeToken.Mark.DOT) && accept(TypeToken.Mark.OPEN))
                        functionAfterOpen(listOf(receiver), family)
                    else Parsed.Invalid
                }

    /** A list before an arrow is a parameter list; one type before no arrow is only grouped. */
    private fun parenthesized(family: String): Parsed<DeclarationTypePattern> =
        typesUntilClose().then { types ->
            when {
                accept(TypeToken.Mark.ARROW) -> type().then { function(types + it, family) }
                types.size == 1 -> nullability(types.single()).then { receiverFunction(it, family) }
                else -> Parsed.Invalid
            }
        }

    private fun receiverFunction(receiver: DeclarationTypePattern, family: String): Parsed<DeclarationTypePattern> =
        when {
            !accept(TypeToken.Mark.DOT) -> Parsed.Value(receiver)
            accept(TypeToken.Mark.OPEN) -> functionAfterOpen(listOf(receiver), family)
            else -> Parsed.Invalid
        }

    private fun functionAfterOpen(
        receiver: List<DeclarationTypePattern>,
        family: String,
    ): Parsed<DeclarationTypePattern> =
        typesUntilClose().then { types ->
            if (accept(TypeToken.Mark.ARROW)) type().then { function(receiver + types + it, family) }
            else Parsed.Invalid
        }

    private fun typesUntilClose(): Parsed<List<DeclarationTypePattern>> =
        if (accept(TypeToken.Mark.CLOSE)) Parsed.Value(emptyList())
        else separated { type() }.then { if (accept(TypeToken.Mark.CLOSE)) Parsed.Value(it) else Parsed.Invalid }

    private fun function(types: List<DeclarationTypePattern>, family: String): Parsed<DeclarationTypePattern> =
        className("$family${types.size - 1}").then { name ->
            Parsed.Value(
                DeclarationTypePattern(
                    name,
                    types.map { DeclarationTypeArgumentPattern.Projected(DeclarationVariance.INVARIANT, it) },
                    DeclarationNullability.NOT_NULL,
                )
            )
        }

    private fun named(): Parsed<DeclarationTypePattern> {
        val token = peek() as? TypeToken.Name ?: return Parsed.Invalid
        position += 1
        return className(token.text).then { name ->
            arguments().then { Parsed.Value(DeclarationTypePattern(name, it, DeclarationNullability.NOT_NULL)) }
        }
    }

    private fun arguments(): Parsed<List<DeclarationTypeArgumentPattern>> =
        if (!accept(TypeToken.Mark.LESS)) Parsed.Value(emptyList())
        else separated { argument() }.then { if (accept(TypeToken.Mark.GREATER)) Parsed.Value(it) else Parsed.Invalid }

    private fun argument(): Parsed<DeclarationTypeArgumentPattern> {
        if (accept(TypeToken.Mark.STAR)) return Parsed.Value(DeclarationTypeArgumentPattern.Star)
        val variance =
            when {
                acceptWord("in") -> DeclarationVariance.IN
                acceptWord("out") -> DeclarationVariance.OUT
                else -> DeclarationVariance.INVARIANT
            }
        return type().then { Parsed.Value(DeclarationTypeArgumentPattern.Projected(variance, it)) }
    }

    private fun nullability(type: DeclarationTypePattern): Parsed<DeclarationTypePattern> =
        when {
            accept(TypeToken.Mark.NULLABLE) -> marked(type, DeclarationNullability.NULLABLE)
            accept(TypeToken.Mark.PLATFORM) -> marked(type, DeclarationNullability.PLATFORM)
            accept(TypeToken.Mark.AND) ->
                if (acceptWord("Any") || acceptWord("kotlin.Any"))
                    marked(type, DeclarationNullability.DEFINITELY_NOT_NULL)
                else Parsed.Invalid
            else -> Parsed.Value(type)
        }

    /** A second mark on one type is not Kotlin. */
    private fun marked(type: DeclarationTypePattern, mark: DeclarationNullability): Parsed<DeclarationTypePattern> =
        if (type.nullability == DeclarationNullability.NOT_NULL) Parsed.Value(type.copy(nullability = mark))
        else Parsed.Invalid

    private fun <Item> separated(item: () -> Parsed<Item>): Parsed<List<Item>> {
        val items = mutableListOf<Item>()
        do {
            when (val next = item()) {
                is Parsed.Value -> items += next.value
                Parsed.Invalid -> return Parsed.Invalid
            }
        } while (accept(TypeToken.Mark.COMMA))
        return Parsed.Value(items)
    }

    private fun className(raw: String): Parsed<DeclarationClassName> =
        when (val name = DeclarationClassName.parse(raw)) {
            is Refinement.Refined -> Parsed.Value(name.value)
            is Refinement.Rejected -> Parsed.Invalid
        }

    private fun peek(): TypeToken = tokens.getOrElse(position) { TypeToken.End }

    private fun accept(mark: TypeToken.Mark): Boolean = (peek() == mark).also { if (it) position += 1 }

    /** The four words are hard or soft keywords of Kotlin in these positions, so none of them names a type. */
    private fun acceptWord(word: String): Boolean = (peek() == TypeToken.Name(word)).also { if (it) position += 1 }

    private companion object {
        const val FUNCTION = "kotlin.Function"
        const val SUSPEND_FUNCTION = "kotlin.coroutines.SuspendFunction"
    }
}
