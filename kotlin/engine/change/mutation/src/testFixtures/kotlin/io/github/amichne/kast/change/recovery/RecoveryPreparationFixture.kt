package io.github.amichne.kast.change.recovery

import io.github.amichne.kast.change.contract.AddDeclarationPlanId
import io.github.amichne.kast.change.contract.PlannedSourcePrecondition
import io.github.amichne.kast.evidence.contract.RecoveryPreimage
import io.github.amichne.kast.evidence.contract.RecoverySourcePath
import io.github.amichne.kast.kernel.Refinement

/** Supplies a partial plan only in tests of recovery refusal and persistence. */
fun recoveryPreparationFixture(
    planId: AddDeclarationPlanId,
    source: RecoverySourcePath,
    precondition: PlannedSourcePrecondition,
    preimage: RecoveryPreimage,
): Refinement<AddDeclarationRecoveryPreparation, AddDeclarationRecoveryPreparationFailure> =
    AddDeclarationRecoveryPreparation.admit(planId, source, precondition, preimage)
