package io.github.amichne.kast.change.recovery

import io.github.amichne.kast.change.contract.AddDeclarationPlanId
import io.github.amichne.kast.change.contract.LiveChangePlan
import io.github.amichne.kast.evidence.contract.MutationPlanBinding
import io.github.amichne.kast.evidence.contract.RecoveryPreimage
import io.github.amichne.kast.evidence.contract.RecoverySourcePath
import io.github.amichne.kast.kernel.Refinement
import io.github.amichne.kast.workspace.contract.WorkspaceSourceContentHash

enum class AddDeclarationRecoveryPreparationFailure {
    PLAN_BINDING_INVALID,
    SOURCE_PATH_INVALID,
    PREIMAGE_MISMATCH,
    WRITE_SET_NOT_SINGLETON,
}

/** Exact semantic change-plan binding plus the exact source content that it replaces. */
class AddDeclarationRecoveryPreparation
private constructor(
    val planId: AddDeclarationPlanId,
    val binding: MutationPlanBinding,
    val source: RecoverySourcePath,
    val expected: WorkspaceSourceContentHash,
    val preimage: RecoveryPreimage,
) {
    companion object {
        fun fromPlan(
            plan: LiveChangePlan,
            preimage: RecoveryPreimage,
        ): Refinement<AddDeclarationRecoveryPreparation, AddDeclarationRecoveryPreparationFailure> {
            val write =
                plan.writes.entries.singleOrNull()
                    ?: return Refinement.Rejected(AddDeclarationRecoveryPreparationFailure.WRITE_SET_NOT_SINGLETON)
            val source =
                when (val parsed = RecoverySourcePath.parse(write.source.path.value)) {
                    is Refinement.Refined -> parsed.value
                    is Refinement.Rejected ->
                        return Refinement.Rejected(AddDeclarationRecoveryPreparationFailure.SOURCE_PATH_INVALID)
                }
            return admit(
                planId = plan.planId,
                source = source,
                expected = write.preimage,
                preimage = preimage,
            )
        }

        /**
         * Proof transition: `(AddDeclarationPlanId, RecoverySourcePath, WorkspaceSourceContentHash, RecoveryPreimage)
         * -> Refinement<AddDeclarationRecoveryPreparation, AddDeclarationRecoveryPreparationFailure>`.
         *
         * Establishes one tamper-evident plan binding whose exact existing bytes calculate to the expected content
         * identity. [AddDeclarationRecoveryPreparationFailure] is the closed expected failure. Raw plan identity and
         * source bytes may enter only at this recovery-admission boundary and leave only at SQLite or physical
         * recovery.
         */
        internal fun admit(
            planId: AddDeclarationPlanId,
            source: RecoverySourcePath,
            expected: WorkspaceSourceContentHash,
            preimage: RecoveryPreimage,
        ): Refinement<AddDeclarationRecoveryPreparation, AddDeclarationRecoveryPreparationFailure> {
            val binding =
                when (val parsed = MutationPlanBinding.parse(planId.value)) {
                    is Refinement.Refined -> parsed.value
                    is Refinement.Rejected ->
                        return Refinement.Rejected(AddDeclarationRecoveryPreparationFailure.PLAN_BINDING_INVALID)
                }
            if (preimage.digest.value != expected.value) {
                return Refinement.Rejected(AddDeclarationRecoveryPreparationFailure.PREIMAGE_MISMATCH)
            }
            return Refinement.Refined(
                AddDeclarationRecoveryPreparation(
                    planId,
                    binding,
                    source,
                    expected,
                    preimage,
                )
            )
        }
    }
}
