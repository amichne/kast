package io.github.amichne.kast.change.contract.replacement

import io.github.amichne.kast.kernel.Refinement
import io.github.amichne.kast.symbol.contract.CompilerSymbolKind
import io.github.amichne.kast.symbol.contract.DeclarationKey

enum class ParameterNameFailure {
    BLANK
}

/** The name of a value parameter, without backticks. */
@JvmInline
value class ParameterName private constructor(val value: String) {
    override fun toString(): String = value

    companion object {
        fun parse(raw: String): Refinement<ParameterName, ParameterNameFailure> =
            if (raw.isBlank()) Refinement.Rejected(ParameterNameFailure.BLANK)
            else Refinement.Refined(ParameterName(raw))
    }
}

/** What a call must show before the recipe changes it. A call that does not show it stays as it is. */
sealed interface ArgumentGuard {
    val parameter: ParameterName

    /** The call passes the literal `null`. The new call drops the argument, because a literal has no effect. */
    data class IsNullLiteral(override val parameter: ParameterName) : ArgumentGuard
}

/** One argument of the new call that takes the source text of one argument of the old call. */
data class TemplateHole(val parameter: ParameterName, val of: ParameterName)

/** What the new call passes to one of its parameters. */
sealed interface TemplateValue {
    /** The argument that the old call passes to [of]. */
    data class Argument(val of: ParameterName) : TemplateValue

    /** A new instance that [constructor] makes from arguments of the old call. */
    data class Construct(val constructor: DeclarationKey.Source, val arguments: List<TemplateHole>) : TemplateValue
}

data class TemplateArgument(val parameter: ParameterName, val value: TemplateValue)

/** Why a recipe has no meaning, whatever the source contains. */
enum class CallReplacementRecipeProblem {
    /** A library declares the function, and a recipe names only functions and constructors of the source. */
    NOT_IN_SOURCE,
    /** The old or the new declaration is not a function. */
    NOT_A_FUNCTION,
    /** The key of a constructed value names no constructor. */
    NOT_A_CONSTRUCTOR,
    /** The old and the new function are the same declaration. */
    SAME_FUNCTION,
    /** The declaration has no parameter with this name. */
    UNKNOWN_PARAMETER,
    /** The recipe passes two values to one parameter, or states two conditions for it. */
    PARAMETER_REPEATED,
    /** The recipe uses an argument of the old call twice, so the new call would evaluate it twice. */
    ARGUMENT_USED_TWICE,
    /** The recipe neither uses an argument of the old call nor states the literal that permits its removal. */
    ARGUMENT_DROPPED,
    /** The recipe passes nothing to a parameter that has no default value. */
    PARAMETER_MISSING,
}

/** The problem and the declaration that it is about. */
sealed interface CallReplacementRecipeFailure {
    val problem: CallReplacementRecipeProblem
    val declaration: DeclarationKey

    data class OfDeclaration(
        override val problem: CallReplacementRecipeProblem,
        override val declaration: DeclarationKey,
    ) : CallReplacementRecipeFailure

    data class OfParameter(
        override val problem: CallReplacementRecipeProblem,
        override val declaration: DeclarationKey,
        val parameter: ParameterName,
    ) : CallReplacementRecipeFailure
}

/**
 * One parameterized call replacement: each call of [old] that passes [guards] becomes the call of [new] that
 * [arguments] describe. The recipe holds no follow-up rewrite, so a phase that Kast cannot honor has no place in it.
 */
@ConsistentCopyVisibility
data class CallReplacementRecipe
private constructor(
    val old: DeclarationKey.Source,
    val new: DeclarationKey.Source,
    val guards: List<ArgumentGuard>,
    val arguments: List<TemplateArgument>,
) {
    /** Each constructor that the new call needs, in the order of first use. */
    val constructors: List<DeclarationKey.Source> =
        arguments
            .mapNotNull { argument ->
                when (val value = argument.value) {
                    is TemplateValue.Argument -> null
                    is TemplateValue.Construct -> value.constructor
                }
            }
            .distinct()

    companion object {
        /** Admits a recipe in which each argument of the old call has at most one use and each parameter one value. */
        fun admit(
            old: DeclarationKey.Source,
            new: DeclarationKey.Source,
            guards: List<ArgumentGuard>,
            arguments: List<TemplateArgument>,
        ): Refinement<CallReplacementRecipe, CallReplacementRecipeFailure> {
            val constructs = arguments.map { it.value }.filterIsInstance<TemplateValue.Construct>()
            val uses = arguments.flatMap { it.value.uses() }
            val failure =
                listOf(old, new)
                    .firstOrNull { it.kind != CompilerSymbolKind.FUNCTION }
                    ?.problem(CallReplacementRecipeProblem.NOT_A_FUNCTION)
                    ?: constructs
                        .map { it.constructor }
                        .firstOrNull { it.kind != CompilerSymbolKind.CONSTRUCTOR }
                        ?.problem(CallReplacementRecipeProblem.NOT_A_CONSTRUCTOR)
                    ?: old.takeIf { it == new }?.problem(CallReplacementRecipeProblem.SAME_FUNCTION)
                    ?: guards.map { it.parameter }.repeated(old, CallReplacementRecipeProblem.PARAMETER_REPEATED)
                    ?: arguments.map { it.parameter }.repeated(new, CallReplacementRecipeProblem.PARAMETER_REPEATED)
                    ?: constructs.firstNotNullOfOrNull { construct ->
                        construct.arguments
                            .map { it.parameter }
                            .repeated(construct.constructor, CallReplacementRecipeProblem.PARAMETER_REPEATED)
                    }
                    ?: (guards.map { it.parameter } + uses).repeated(
                        old,
                        CallReplacementRecipeProblem.ARGUMENT_USED_TWICE,
                    )
            return if (failure == null) Refinement.Refined(CallReplacementRecipe(old, new, guards, arguments))
            else Refinement.Rejected(failure)
        }
    }
}

/** The parameters of the old function whose arguments this value holds, in the order of evaluation. */
internal fun TemplateValue.uses(): List<ParameterName> =
    when (this) {
        is TemplateValue.Argument -> listOf(of)
        is TemplateValue.Construct -> arguments.map { it.of }
    }

private fun DeclarationKey.problem(problem: CallReplacementRecipeProblem) =
    CallReplacementRecipeFailure.OfDeclaration(problem, this)

private fun List<ParameterName>.repeated(
    declaration: DeclarationKey.Source,
    problem: CallReplacementRecipeProblem,
): CallReplacementRecipeFailure? = groupBy {
    it
}
    .entries
    .firstOrNull { it.value.size > 1 }
    ?.let { CallReplacementRecipeFailure.OfParameter(problem, declaration, it.key) }
