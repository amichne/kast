package io.github.amichne.kast.runtime.hosted.packs

import com.intellij.openapi.project.Project
import io.github.amichne.kast.kernel.EvidenceEnvelope
import io.github.amichne.kast.kernel.OperationOutcome
import io.github.amichne.kast.kernel.Refinement
import io.github.amichne.kast.protocol.contract.CallbackEffectPackIngress
import io.github.amichne.kast.protocol.contract.CanonicalOperation
import io.github.amichne.kast.protocol.contract.PacksCheckQualification
import io.github.amichne.kast.protocol.contract.PacksCheckRejection
import io.github.amichne.kast.protocol.contract.PacksCheckResult
import io.github.amichne.kast.protocol.contract.QueryCallbackEffectPackFailureDocument
import io.github.amichne.kast.protocol.wire.CanonicalOperationWireBindings
import io.github.amichne.kast.query.protocol.evidenceBasis
import io.github.amichne.kast.relation.intellij.CallbackEffectPackCheck
import io.github.amichne.kast.relation.intellij.IntellijCallbackEffectRuleBinder
import io.github.amichne.kast.runtime.hosted.HostedResponse
import io.github.amichne.kast.workspace.contract.CanonicalWorkspaceRoot
import io.github.amichne.kast.workspace.intellij.read.hosted.HostedSemanticReadContext
import java.nio.file.Path

/**
 * Lists every declared pack and binds each rule on this read, without running a query. A manifest that cannot be read
 * rejects the check; a pack or rule that a `--packs` run would reject qualifies it.
 */
internal suspend fun checkHostedCallbackEffectPacks(
    project: Project,
    context: HostedSemanticReadContext,
): HostedResponse {
    fun envelope(result: PacksCheckResult) =
        EvidenceEnvelope(CanonicalOperation.PACKS_CHECK.id, context.authority.evidenceBasis(), result)
    val outcome: OperationOutcome<PacksCheckResult, PacksCheckQualification, PacksCheckRejection> =
        when (val check = callbackEffectPackCheck(project, context.authority.workspaceRoot)) {
            is CallbackEffectPackCheck.Applicable -> OperationOutcome.Complete(envelope(check.result))
            is CallbackEffectPackCheck.Rejecting ->
                OperationOutcome.Qualified(envelope(check.result), PacksCheckQualification.PACKS_REJECTED)
            is CallbackEffectPackCheck.Unavailable -> OperationOutcome.Rejected(PacksCheckRejection(check.cause))
        }
    return HostedResponse.Canonical.encode(CanonicalOperationWireBindings.packsCheck, outcome, context.limits)
}

/** Reads the manifest and every pack it declares from disk, then binds each admitted pack's rules on this read. */
internal suspend fun callbackEffectPackCheck(project: Project, root: CanonicalWorkspaceRoot): CallbackEffectPackCheck =
    when (val inventory = CallbackEffectPackIngress.inventory(HostedCallbackEffectPackFiles(Path.of(root.value)))) {
        is Refinement.Rejected ->
            CallbackEffectPackCheck.Unavailable(QueryCallbackEffectPackFailureDocument.from(inventory.failure))
        is Refinement.Refined -> IntellijCallbackEffectRuleBinder.check(project, root, inventory.value)
    }
