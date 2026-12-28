package io.github.amichne.kast.cli.publicshell

import io.github.amichne.kast.kernel.Refinement

internal fun callReplacementCommand(
    workspace: PublicCliWorkspace,
    arguments: LexicalArguments,
): Refinement<PublicCliCommand, PublicCliArgumentFailure> {
    val recipe =
        when (val request = arguments[PublicCliFlag.REQUEST]) {
            null -> return PublicCliFlag.REQUEST.missingValue()
            "" -> return PublicCliFlag.REQUEST.invalidValue()
            else -> requestDocument(request)
        }
    return when (val waivers = waivers(arguments)) {
        is Refinement.Rejected -> waivers
        is Refinement.Refined ->
            Refinement.Refined(PublicCliCommand.PlanCallReplacement(workspace, recipe, waivers.value))
    }
}

/** A baseline has no scope, so only its rule says which calls the waivers count. */
private fun waivers(arguments: LexicalArguments): Refinement<PublicCliWaivers, PublicCliArgumentFailure> {
    val rule = arguments[PublicCliFlag.RULE]
    val baseline = arguments[PublicCliFlag.BASELINE]
    return when {
        rule == null && baseline == null -> Refinement.Refined(PublicCliWaivers.None)
        rule == null -> PublicCliFlag.BASELINE.conflicts(PublicCliCombination.BASELINE_WITH_RULE)
        baseline == null -> PublicCliFlag.RULE.conflicts(PublicCliCombination.RULE_WITH_BASELINE)
        rule.isEmpty() -> PublicCliFlag.RULE.invalidValue()
        baseline.isEmpty() -> PublicCliFlag.BASELINE.invalidValue()
        else -> Refinement.Refined(PublicCliWaivers.OfRule(rule, baseline))
    }
}
