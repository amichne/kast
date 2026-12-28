package io.github.amichne.kast.change.contract.replacement

import io.github.amichne.kast.symbol.contract.DeclarationKey
import io.github.amichne.kast.symbol.contract.ExactDeclarationTextRange

/** What the source shows about an argument without a claim about its value. */
enum class ArgumentForm {
    NULL_LITERAL,
    OTHER,
}

/** One argument that the compiler maps to a parameter of the old function. */
data class ObservedArgument(
    val parameter: ParameterName,
    val expression: ExactDeclarationTextRange,
    val form: ArgumentForm,
)

enum class ObservedTypeArguments {
    ABSENT,
    WRITTEN,
}

/** How the source writes the name of the old function. */
enum class NameSpelling {
    SHORT,
    QUALIFIED,
}

/**
 * One resolved call of the old function. [expression] is the text that a change replaces, with a package qualifier when
 * the source writes one. [arguments] and [comments] follow the order of the source.
 */
data class ObservedCall(
    val expression: ExactDeclarationTextRange,
    val spelling: NameSpelling,
    val typeArguments: ObservedTypeArguments,
    val arguments: List<ObservedArgument>,
    val comments: List<ExactDeclarationTextRange>,
)

/** A part of the new text of a call. */
sealed interface ReplacementPiece {
    data class Written(val text: String) : ReplacementPiece

    /** Text of the old call that stays, with each change inside it. */
    data class Kept(val range: ExactDeclarationTextRange) : ReplacementPiece
}

/** How the new call writes its names. */
data class ReplacementSpelling(val function: NameSpelling, val constructors: NameSpelling)

/** A call that meets each condition of the recipe. It has no result yet: only the compiler gives one. */
class EligibleCall internal constructor(val observed: ObservedCall, private val call: ResolvedCall) {
    val first: ReplacementSpelling = ReplacementSpelling(observed.spelling, observed.spelling)

    /** The new text of the call. Each kept argument occurs once and in the order of the old call. */
    fun pieces(spelling: ReplacementSpelling): List<ReplacementPiece> = buildList {
        written("${call.function.spelled(spelling.function)}(")
        call.arguments.forEachIndexed { index, argument ->
            if (index > 0) written(", ")
            written(argument.passing.prefix())
            when (val value = argument.value) {
                is ResolvedValue.Kept -> add(ReplacementPiece.Kept(value.range))
                is ResolvedValue.Construct -> {
                    written("${value.constructor.spelled(spelling.constructors)}(")
                    value.arguments.forEachIndexed { position, inner ->
                        if (position > 0) written(", ")
                        written(inner.passing.prefix())
                        add(ReplacementPiece.Kept(inner.range))
                    }
                    written(")")
                }
            }
        }
        written(")")
    }
}

sealed interface CallEligibility {
    data class Eligible(val call: EligibleCall) : CallEligibility

    data class Stays(val detail: ResidueDetail) : CallEligibility
}

/** Decides each condition of the recipe from the facts of [call] alone. */
fun BoundCallReplacement.eligibility(call: ObservedCall): CallEligibility {
    val read = recipe.guards.map { it.parameter } + holes
    val kept = call.arguments.filter { it.parameter in holes }
    return when {
        call.typeArguments == ObservedTypeArguments.WRITTEN -> CallEligibility.Stays(ResidueDetail.TYPE_ARGUMENTS)
        read.any { parameter -> call.arguments.count { it.parameter == parameter } != 1 } ->
            CallEligibility.Stays(ResidueDetail.ARGUMENT_OMITTED)
        recipe.guards.any { !it.passes(call) } -> CallEligibility.Stays(ResidueDetail.ARGUMENT_NOT_NULL_LITERAL)
        kept.map { it.parameter } != holes -> CallEligibility.Stays(ResidueDetail.EVALUATION_ORDER)
        call.comments.any { comment -> kept.none { it.expression.contains(comment) } } ->
            CallEligibility.Stays(ResidueDetail.COMMENT_LOST)
        else -> CallEligibility.Eligible(EligibleCall(call, resolve(kept.associate { it.parameter to it.expression })))
    }
}

private fun ArgumentGuard.passes(call: ObservedCall): Boolean =
    when (this) {
        is ArgumentGuard.IsNullLiteral ->
            call.arguments.filter { it.parameter == parameter }.all { it.form == ArgumentForm.NULL_LITERAL }
    }

internal class ResolvedCall(val function: DeclarationKey.Source, val arguments: List<ResolvedArgument>)

internal class ResolvedArgument(val passing: ArgumentPassing, val value: ResolvedValue)

internal class ResolvedHole(val passing: ArgumentPassing, val range: ExactDeclarationTextRange)

internal sealed interface ResolvedValue {
    class Kept(val range: ExactDeclarationTextRange) : ResolvedValue

    class Construct(val constructor: DeclarationKey.Source, val arguments: List<ResolvedHole>) : ResolvedValue
}

private fun BoundCallReplacement.resolve(ranges: Map<ParameterName, ExactDeclarationTextRange>): ResolvedCall =
    ResolvedCall(
        recipe.new,
        arguments.map { argument ->
            ResolvedArgument(
                argument.passing,
                when (val value = argument.value) {
                    is PassedValue.Hole -> ResolvedValue.Kept(ranges.getValue(value.of))
                    is PassedValue.Construct ->
                        ResolvedValue.Construct(
                            value.constructor,
                            value.arguments.map { ResolvedHole(it.passing, ranges.getValue(it.of)) },
                        )
                },
            )
        },
    )

private fun MutableList<ReplacementPiece>.written(text: String) {
    if (text.isNotEmpty()) add(ReplacementPiece.Written(text))
}

private fun ArgumentPassing.prefix(): String =
    when (this) {
        ArgumentPassing.Positional -> ""
        is ArgumentPassing.Named -> "${parameter.value.kotlinIdentifier()} = "
    }

private fun DeclarationKey.spelled(spelling: NameSpelling): String =
    when (spelling) {
        NameSpelling.SHORT -> qualifiedName.substringAfterLast('.').kotlinIdentifier()
        NameSpelling.QUALIFIED -> qualifiedName.split('.').joinToString(".") { it.kotlinIdentifier() }
    }

internal fun ExactDeclarationTextRange.contains(other: ExactDeclarationTextRange): Boolean =
    startInclusive <= other.startInclusive && other.endExclusive <= endExclusive

private val plainIdentifier = Regex("[\\p{L}_][\\p{L}\\p{Nd}_]*")

/** Kotlin accepts backticks around each identifier, so only a plain name that is not a hard keyword goes without. */
private fun String.kotlinIdentifier(): String =
    if (plainIdentifier.matches(this) && this !in hardKeywords) this else "`$this`"

private val hardKeywords =
    setOf(
        "as",
        "break",
        "class",
        "continue",
        "do",
        "else",
        "false",
        "for",
        "fun",
        "if",
        "in",
        "interface",
        "is",
        "null",
        "object",
        "package",
        "return",
        "super",
        "this",
        "throw",
        "true",
        "try",
        "typealias",
        "typeof",
        "val",
        "var",
        "when",
        "while",
    )
