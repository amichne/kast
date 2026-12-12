package io.github.amichne.kast.change.apply

import io.github.amichne.kast.change.recovery.AddDeclarationRecoveryOperationFailure
import io.github.amichne.kast.change.recovery.AddDeclarationRecoveryPreparation
import io.github.amichne.kast.change.recovery.AppliedAddDeclarationRecovery
import io.github.amichne.kast.change.recovery.PrepareAddDeclarationRecoveryResult
import io.github.amichne.kast.change.recovery.PreparedAddDeclarationRecovery
import io.github.amichne.kast.change.recovery.RecoveryPreparationPort
import io.github.amichne.kast.kernel.Refinement

/** One permission paired with the exact durable record which admitted it. */
class PreparedMutation
private constructor(
    val authority: MutationAuthority,
    val recovery: PreparedAddDeclarationRecovery,
) {
    /** Only the writer's observation and the applied transition of this attempt can settle it. */
    fun confirm(
        write: AppliedSourceWrite,
        recorded: AppliedAddDeclarationRecovery,
    ): Refinement<AppliedUnverified, SourceWriteFailure> =
        if (write.authority === authority && recorded.prepared === recovery) {
            Refinement.Refined(AppliedUnverified.issue(authority, write, recorded))
        } else {
            Refinement.Rejected(SourceWriteFailure.OBSERVATION_FAILED)
        }

    companion object {
        fun prepare(
            request: AddDeclarationApplyRequest,
            observed: ObservedMutationPrecondition,
            paths: MutationPathSyntax,
            recovery: RecoveryPreparationPort,
        ): Refinement<PreparedMutation, AddDeclarationApplyFailure> {
            val admitted =
                when (val result = MutationAdmissionService(paths).admit(request, observed)) {
                    is Refinement.Refined -> result.value
                    is Refinement.Rejected ->
                        return Refinement.Rejected(AddDeclarationApplyFailure.Admission(result.failure))
                }
            val input =
                when (
                    val result = AddDeclarationRecoveryPreparation.fromPlan(request.plan, observed.recoveryPreimage)
                ) {
                    is Refinement.Refined -> result.value
                    is Refinement.Rejected ->
                        return Refinement.Rejected(AddDeclarationApplyFailure.RecoveryPreparation(result.failure))
                }
            val prepared =
                when (val result = recovery.prepare(input)) {
                    is PrepareAddDeclarationRecoveryResult.Prepared -> result.recovery
                    is PrepareAddDeclarationRecoveryResult.Rejected ->
                        return Refinement.Rejected(AddDeclarationApplyFailure.RecoveryEvidence(result.failure))
                }
            if (prepared.input !== input) {
                return Refinement.Rejected(
                    AddDeclarationApplyFailure.RecoveryEvidence(
                        AddDeclarationRecoveryOperationFailure.ContractViolation
                    )
                )
            }
            return Refinement.Refined(PreparedMutation(MutationAuthority.issue(admitted, prepared), prepared))
        }
    }
}
