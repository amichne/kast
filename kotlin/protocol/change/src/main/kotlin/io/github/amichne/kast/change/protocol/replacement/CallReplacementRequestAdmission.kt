package io.github.amichne.kast.change.protocol.replacement

import io.github.amichne.kast.change.contract.replacement.ArgumentGuard
import io.github.amichne.kast.change.contract.replacement.CallReplacementRecipe
import io.github.amichne.kast.change.contract.replacement.CallReplacementRecipeFailure
import io.github.amichne.kast.change.contract.replacement.CallReplacementRecipeProblem
import io.github.amichne.kast.change.contract.replacement.ParameterName
import io.github.amichne.kast.change.contract.replacement.TemplateArgument
import io.github.amichne.kast.change.contract.replacement.TemplateHole
import io.github.amichne.kast.change.contract.replacement.TemplateValue
import io.github.amichne.kast.kernel.Refinement
import io.github.amichne.kast.protocol.contract.CallArgumentConditionDocument
import io.github.amichne.kast.protocol.contract.CallArgumentValueDocument
import io.github.amichne.kast.protocol.contract.CallReplacementPlanRejection
import io.github.amichne.kast.protocol.contract.CallReplacementRecipeDocument
import io.github.amichne.kast.protocol.contract.DeclarationKeyDocument
import io.github.amichne.kast.protocol.contract.ProtocolText
import io.github.amichne.kast.symbol.contract.DeclarationKey

/** The recipe that a document states, or the reason that no source can give it a meaning. */
internal fun CallReplacementRecipeDocument.recipe(): Refinement<CallReplacementRecipe, CallReplacementRecipeFailure> {
    val old =
        when (val declared = old.source()) {
            is Refinement.Refined -> declared.value
            is Refinement.Rejected -> return declared
        }
    val new =
        when (val declared = new.source()) {
            is Refinement.Refined -> declared.value
            is Refinement.Rejected -> return declared
        }
    val templates = mutableListOf<TemplateArgument>()
    for (argument in arguments.values) {
        when (val value = argument.value.template()) {
            is Refinement.Refined -> templates += TemplateArgument(argument.parameter.parameterName(), value.value)
            is Refinement.Rejected -> return value
        }
    }
    return CallReplacementRecipe.admit(
        old = old,
        new = new,
        guards =
            conditions.values.map { condition ->
                when (condition) {
                    is CallArgumentConditionDocument.ArgumentIsNullLiteral ->
                        ArgumentGuard.IsNullLiteral(condition.parameter.parameterName())
                }
            },
        arguments = templates,
    )
}

private fun CallArgumentValueDocument.template(): Refinement<TemplateValue, CallReplacementRecipeFailure> =
    when (this) {
        is CallArgumentValueDocument.Argument -> Refinement.Refined(TemplateValue.Argument(of.parameterName()))
        is CallArgumentValueDocument.Construct ->
            when (val declared = constructor.source()) {
                is Refinement.Refined ->
                    Refinement.Refined(
                        TemplateValue.Construct(
                            declared.value,
                            arguments.values.map { TemplateHole(it.parameter.parameterName(), it.of.parameterName()) },
                        )
                    )
                is Refinement.Rejected -> declared
            }
    }

internal fun CallReplacementRecipeFailure.rejection(): CallReplacementPlanRejection =
    when (this) {
        is CallReplacementRecipeFailure.OfDeclaration ->
            CallReplacementPlanRejection.Recipe(problem.document(), DeclarationKeyDocument.from(declaration))
        is CallReplacementRecipeFailure.OfParameter ->
            CallReplacementPlanRejection.Recipe(
                problem.document(),
                DeclarationKeyDocument.from(declaration),
                ProtocolText.parse(parameter.value).admitted(),
            )
    }

/** The document type admits only the text of a key. */
private fun DeclarationKeyDocument.source(): Refinement<DeclarationKey.Source, CallReplacementRecipeFailure> =
    when (val key = DeclarationKey.parse(value).admitted()) {
        is DeclarationKey.Source -> Refinement.Refined(key)
        is DeclarationKey.Library ->
            Refinement.Rejected(
                CallReplacementRecipeFailure.OfDeclaration(CallReplacementRecipeProblem.NOT_IN_SOURCE, key)
            )
    }

/** Bounded text is not blank, and a parameter name asks no more. */
private fun ProtocolText.parameterName(): ParameterName = ParameterName.parse(value).admitted()

/** A value that an earlier type already proves. */
internal fun <Value> Refinement<Value, *>.admitted(): Value =
    when (this) {
        is Refinement.Refined -> value
        is Refinement.Rejected -> error("An admitted call replacement value lost its proof: $failure")
    }
