package io.github.amichne.kast.change.recovery

import io.github.amichne.kast.change.contract.AddDeclarationPlanId
import io.github.amichne.kast.evidence.contract.RecoveryPreimage
import io.github.amichne.kast.evidence.contract.RecoverySourcePath
import io.github.amichne.kast.kernel.Refinement
import io.github.amichne.kast.workspace.contract.WorkspaceSourceContentHash

/** Supplies a partial plan only in tests of recovery refusal and persistence. */
fun recoveryPreparationFixture(
    planId: AddDeclarationPlanId,
    source: RecoverySourcePath,
    expected: WorkspaceSourceContentHash,
    preimage: RecoveryPreimage,
): Refinement<AddDeclarationRecoveryPreparation, AddDeclarationRecoveryPreparationFailure> =
    AddDeclarationRecoveryPreparation.admit(planId, source, expected, preimage)
