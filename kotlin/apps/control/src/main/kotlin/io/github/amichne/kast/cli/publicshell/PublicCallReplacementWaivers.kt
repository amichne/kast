package io.github.amichne.kast.cli.publicshell

import io.github.amichne.kast.cli.direct.CommandOperation
import io.github.amichne.kast.cli.direct.KastDirectToolSession
import io.github.amichne.kast.cli.rpc.ToolRpcFailure
import io.github.amichne.kast.coordinator.DaemonCanonicalRead
import io.github.amichne.kast.kernel.Refinement
import io.github.amichne.kast.protocol.contract.BoundedProtocolList
import io.github.amichne.kast.protocol.contract.CallReplacementPlanRequest
import io.github.amichne.kast.protocol.contract.CallReplacementRecipeDocument
import io.github.amichne.kast.protocol.contract.ProtocolText
import io.github.amichne.kast.protocol.contract.WaivedCallDocument

/**
 * Plans [recipe] and keeps each call that `kast rule check` reports as waived.
 *
 * The check runs first in the same session. It names each call by the reference that Kast issued for it, and the Host
 * refuses such a reference after a change of the source. So a plan never keeps a call that the check did not see. It
 * never changes a call that a waiver can accept but the check did not see either: then there is no plan.
 */
internal fun prepareWaivedPlan(
    recipe: CallReplacementRecipeDocument,
    waivers: PublicCliWaivers.OfRule,
    workspace: PublicCliWorkspace,
    plan: PublicCallReplacementPlan,
): PublicPreparedOutput {
    val rule =
        when (val read = readRule(waivers.rule, plan.directory)) {
            is Refinement.Rejected -> return plan.reject(read.failure)
            is Refinement.Refined -> read.value
        }
    if (rule.constraint.targetKey != recipe.old) return plan.reject(RuleFileFailure.OtherFunction)
    val accepted =
        when (
            val read =
                readAcceptedCalls(path = waivers.baseline, rule = rule, directory = plan.directory, today = plan.today)
        ) {
            is Refinement.Rejected -> return plan.reject(read.failure)
            is Refinement.Refined -> read.value
        }
    return prepareComposite(workspace, plan.directory, plan.session) { installed, root ->
        val checker = RuleChecker(sessionSitesTool(installed), workspaceFiles(root))
        when (val waived = checker.waivedCalls(rule, accepted)) {
            is Refinement.Rejected -> presentSites(waived.failure)
            is Refinement.Refined ->
                when (val calls = waived.value) {
                    is RuleWaivedCalls.NotConfirmed -> presentUnconfirmedWaivers(calls.report, plan.diagnostic)
                    is RuleWaivedCalls.Confirmed -> {
                        calls.report(plan.diagnostic)
                        planAround(calls.calls, recipe, installed)
                    }
                }
        }
    }
}

private fun planAround(
    waived: List<RuleWaivedReference>,
    recipe: CallReplacementRecipeDocument,
    session: KastDirectToolSession,
): PublicPreparedOutput {
    val calls = mutableListOf<WaivedCallDocument>()
    for (call in waived) {
        when (val reference = ProtocolText.parse(call.reference.occurrence.candidateSelector)) {
            is Refinement.Rejected -> return presentSites(SitesStop.Refused(SitesRefusalReason.CANDIDATE_MISSING))
            is Refinement.Refined -> calls += WaivedCallDocument(reference.value, call.waiver.terms())
        }
    }
    return when (val listed = BoundedProtocolList.create(calls)) {
        // A plan takes no more references than one list holds, so it could not list these calls either.
        is Refinement.Rejected -> publicFailure(ToolRpcFailure.REQUEST_TOO_LARGE)
        is Refinement.Refined ->
            invokeCommandOperation(
                CommandOperation.Read(
                    DaemonCanonicalRead.CallReplacementPlan(CallReplacementPlanRequest(recipe, listed.value))
                ),
                session,
            )
    }
}
