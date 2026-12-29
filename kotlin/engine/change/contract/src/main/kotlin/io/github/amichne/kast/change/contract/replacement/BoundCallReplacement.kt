package io.github.amichne.kast.change.contract.replacement

import io.github.amichne.kast.kernel.Refinement
import io.github.amichne.kast.symbol.contract.DeclarationKey

enum class ParameterPresence {
    REQUIRED,
    /** The declaration gives the parameter a default value. */
    OPTIONAL,
}

data class SignatureParameter(val name: ParameterName, val presence: ParameterPresence)

/** The value parameters of one declaration, in the order of its source. */
data class CallableSignature(val declaration: DeclarationKey.Source, val parameters: List<SignatureParameter>)

/** The signatures that the compiler gives for the declarations of one recipe. */
data class RecipeSignatures(
    val old: CallableSignature,
    val new: CallableSignature,
    val constructors: List<CallableSignature>,
)

/** How the new call names a parameter. */
sealed interface ArgumentPassing {
    data object Positional : ArgumentPassing

    data class Named(val parameter: ParameterName) : ArgumentPassing
}

/** One argument of the new call or of a constructor call in it. */
data class PassedHole(val passing: ArgumentPassing, val of: ParameterName)

sealed interface PassedValue {
    data class Hole(val of: ParameterName) : PassedValue

    data class Construct(val constructor: DeclarationKey.Source, val arguments: List<PassedHole>) : PassedValue
}

data class PassedArgument(val passing: ArgumentPassing, val value: PassedValue)

/** A recipe whose parameters exist, and that says what happens to each argument of the old call. */
@ConsistentCopyVisibility
data class BoundCallReplacement
private constructor(val recipe: CallReplacementRecipe, val arguments: List<PassedArgument>) {
    /** The parameters of the old function whose arguments the new call holds, in the order of evaluation. */
    val holes: List<ParameterName> = recipe.arguments.flatMap { it.value.uses() }

    companion object {
        /**
         * Compares [recipe] with the declarations that its keys name. Without this proof, a call could lose an argument
         * that has an effect.
         */
        fun bind(
            recipe: CallReplacementRecipe,
            signatures: RecipeSignatures,
        ): Refinement<BoundCallReplacement, CallReplacementRecipeFailure> {
            val used = recipe.guards.map { it.parameter } + recipe.arguments.flatMap { it.value.uses() }
            val dropped = signatures.old.parameters.map { it.name }.firstOrNull { it !in used }
            val failure =
                signatures.old.unknown(used)
                    ?: dropped?.let { signatures.old.problem(CallReplacementRecipeProblem.ARGUMENT_DROPPED, it) }
                    ?: signatures.new.incomplete(recipe.arguments.map { it.parameter })
                    ?: recipe.constructs().firstNotNullOfOrNull { construct ->
                        signatures.of(construct).incomplete(construct.arguments.map { it.parameter })
                    }
            return if (failure == null)
                Refinement.Refined(BoundCallReplacement(recipe, recipe.passedArguments(signatures)))
            else Refinement.Rejected(failure)
        }
    }
}

private fun CallReplacementRecipe.constructs(): List<TemplateValue.Construct> =
    arguments.map { it.value }.filterIsInstance<TemplateValue.Construct>()

private fun RecipeSignatures.of(construct: TemplateValue.Construct): CallableSignature = constructors.first {
    it.declaration == construct.constructor
}

private fun CallReplacementRecipe.passedArguments(signatures: RecipeSignatures): List<PassedArgument> {
    val passing = signatures.new.passing(arguments.map { it.parameter })
    return arguments.zip(passing) { argument, passed ->
        PassedArgument(
            passed,
            when (val value = argument.value) {
                is TemplateValue.Argument -> PassedValue.Hole(value.of)
                is TemplateValue.Construct -> {
                    val inner = signatures.of(value).passing(value.arguments.map { it.parameter })
                    PassedValue.Construct(
                        value.constructor,
                        value.arguments.zip(inner) { hole, innerPassing -> PassedHole(innerPassing, hole.of) },
                    )
                }
            },
        )
    }
}

/** The arguments that follow the order of the declaration need no name. From the first other one, each has its name. */
private fun CallableSignature.passing(passed: List<ParameterName>): List<ArgumentPassing> {
    val ordered = passed.zip(parameters).takeWhile { (name, parameter) -> name == parameter.name }.size
    return passed.mapIndexed { index, name ->
        if (index < ordered) ArgumentPassing.Positional else ArgumentPassing.Named(name)
    }
}

private fun CallableSignature.incomplete(passed: List<ParameterName>): CallReplacementRecipeFailure? =
    unknown(passed)
        ?: parameters
            .firstOrNull { it.presence == ParameterPresence.REQUIRED && it.name !in passed }
            ?.let { problem(CallReplacementRecipeProblem.PARAMETER_MISSING, it.name) }

private fun CallableSignature.unknown(names: List<ParameterName>): CallReplacementRecipeFailure? =
    names
        .firstOrNull { name -> parameters.none { it.name == name } }
        ?.let { problem(CallReplacementRecipeProblem.UNKNOWN_PARAMETER, it) }

private fun CallableSignature.problem(problem: CallReplacementRecipeProblem, parameter: ParameterName) =
    CallReplacementRecipeFailure.OfParameter(problem, declaration, parameter)
