package io.github.amichne.kast.change.protocol.replacement

import io.github.amichne.kast.change.contract.replacement.ArgumentGuard
import io.github.amichne.kast.change.contract.replacement.CallReplacementRecipe
import io.github.amichne.kast.change.contract.replacement.CallReplacementRecipeFailure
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
internal fun CallReplacementRecipeDocument.recipe(): Refinement<CallReplacementRecipe, CallReplacementRecipeFailure> =
    CallReplacementRecipe.admit(
        old = old.key(),
        new = new.key(),
        guards =
            conditions.values.map { condition ->
                when (condition) {
                    is CallArgumentConditionDocument.ArgumentIsNullLiteral ->
                        ArgumentGuard.IsNullLiteral(condition.parameter.parameterName())
                }
            },
        arguments = arguments.values.map { TemplateArgument(it.parameter.parameterName(), it.value.template()) },
    )

private fun CallArgumentValueDocument.template(): TemplateValue =
    when (this) {
        is CallArgumentValueDocument.Argument -> TemplateValue.Argument(of.parameterName())
        is CallArgumentValueDocument.Construct ->
            TemplateValue.Construct(
                constructor.key(),
                arguments.values.map { TemplateHole(it.parameter.parameterName(), it.of.parameterName()) },
            )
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
private fun DeclarationKeyDocument.key(): DeclarationKey = DeclarationKey.parse(value).admitted()

/** Bounded text is not blank, and a parameter name asks no more. */
private fun ProtocolText.parameterName(): ParameterName = ParameterName.parse(value).admitted()

/** A value that an earlier type already proves. */
internal fun <Value> Refinement<Value, *>.admitted(): Value =
    when (this) {
        is Refinement.Refined -> value
        is Refinement.Rejected -> error("An admitted call replacement value lost its proof: $failure")
    }
