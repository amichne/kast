package io.github.amichne.kast.runtime.hosted.effects

import com.intellij.openapi.project.Project
import io.github.amichne.kast.kernel.EvidenceEnvelope
import io.github.amichne.kast.kernel.OperationOutcome
import io.github.amichne.kast.kernel.Refinement
import io.github.amichne.kast.protocol.contract.CanonicalOperation
import io.github.amichne.kast.protocol.contract.DeclaredEffectSetIngress
import io.github.amichne.kast.protocol.contract.DeclaredEffectsCheckQualification
import io.github.amichne.kast.protocol.contract.DeclaredEffectsCheckRejection
import io.github.amichne.kast.protocol.contract.DeclaredEffectsCheckResult
import io.github.amichne.kast.protocol.contract.QueryDeclaredEffectSetFailureDocument
import io.github.amichne.kast.protocol.wire.CanonicalOperationWireBindings
import io.github.amichne.kast.query.protocol.evidenceBasis
import io.github.amichne.kast.relation.intellij.CallbackEffectRuleCheckRead
import io.github.amichne.kast.relation.intellij.DeclaredEffectSetCheck
import io.github.amichne.kast.relation.intellij.IntellijCallbackEffectRuleBinder
import io.github.amichne.kast.runtime.hosted.HostedResponse
import io.github.amichne.kast.runtime.hosted.HostedSemanticBudgets
import io.github.amichne.kast.workspace.intellij.read.hosted.HostedSemanticReadContext
import java.nio.file.Path

/**
 * Lists every declared set, binds each rule on this read, and reads each bound rule's parameter once with a query's
 * budget, without running a query. A manifest that cannot be read rejects the check. A set or rule that a
 * `--declared-effects` run would reject, refute, or leave open qualifies it, and so does a rule whose answer the
 * compiler already proves.
 */
internal suspend fun checkHostedDeclaredEffectSets(
    project: Project,
    context: HostedSemanticReadContext,
): HostedResponse {
    fun envelope(result: DeclaredEffectsCheckResult) =
        EvidenceEnvelope(CanonicalOperation.DECLARED_EFFECTS_CHECK.id, context.authority.evidenceBasis(), result)
    val outcome:
        OperationOutcome<
            DeclaredEffectsCheckResult,
            DeclaredEffectsCheckQualification,
            DeclaredEffectsCheckRejection,
        > =
        when (val check = declaredEffectSetCheck(project, context.ruleCheckRead())) {
            is DeclaredEffectSetCheck.Applicable -> OperationOutcome.Complete(envelope(check.result))
            is DeclaredEffectSetCheck.CompilerProven ->
                OperationOutcome.Qualified(
                    envelope(check.result),
                    DeclaredEffectsCheckQualification.RULES_COMPILER_PROVEN,
                )
            is DeclaredEffectSetCheck.Rejecting ->
                OperationOutcome.Qualified(envelope(check.result), DeclaredEffectsCheckQualification.RULES_NOT_APPLIED)
            is DeclaredEffectSetCheck.Unavailable ->
                OperationOutcome.Rejected(DeclaredEffectsCheckRejection(check.cause))
        }
    return HostedResponse.Canonical.encode(CanonicalOperationWireBindings.declaredEffectsCheck, outcome, context.limits)
}

/** Reads the manifest and every set it declares from disk, then binds and reads each admitted set's rules. */
internal suspend fun declaredEffectSetCheck(
    project: Project,
    read: CallbackEffectRuleCheckRead,
): DeclaredEffectSetCheck =
    when (
        val inventory =
            DeclaredEffectSetIngress.inventory(
                HostedDeclaredEffectSetFiles(Path.of(read.authority.workspaceRoot.value))
            )
    ) {
        is Refinement.Rejected ->
            DeclaredEffectSetCheck.Unavailable(QueryDeclaredEffectSetFailureDocument.from(inventory.failure))
        is Refinement.Refined -> IntellijCallbackEffectRuleBinder.check(project, read, inventory.value)
    }

/** The lease, model, and one-hop budget a query on this read would have. */
private fun HostedSemanticReadContext.ruleCheckRead(): CallbackEffectRuleCheckRead =
    CallbackEffectRuleCheckRead(
        authority = authority,
        model = model,
        budget = HostedSemanticBudgets(limits, executionBudget).hostedRelationBudget,
        limits = limits,
        observation = observation,
    )
