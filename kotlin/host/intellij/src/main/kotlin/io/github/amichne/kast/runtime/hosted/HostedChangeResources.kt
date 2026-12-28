package io.github.amichne.kast.runtime.hosted

import io.github.amichne.kast.change.apply.LiveMutationAttemptStore
import io.github.amichne.kast.change.contract.LiveChangePlanStore
import io.github.amichne.kast.change.verify.LiveChangeReceiptStore
import io.github.amichne.kast.evidence.contract.EditResolutionStore
import io.github.amichne.kast.evidence.contract.HostedWorkspaceStateLocation
import io.github.amichne.kast.evidence.contract.KastUserStateRoot
import io.github.amichne.kast.evidence.contract.MutationRecoveryEvidenceStore
import io.github.amichne.kast.evidence.contract.MutationRecoveryInspection
import io.github.amichne.kast.evidence.sqlite.SqliteHostedChangeStores
import io.github.amichne.kast.kernel.Refinement
import io.github.amichne.kast.workspace.contract.CanonicalWorkspaceRoot
import java.nio.file.Path

internal data class HostedChangeResources(
    val location: HostedWorkspaceStateLocation,
    val plans: LiveChangePlanStore,
    val attempts: LiveMutationAttemptStore,
    val journal: MutationRecoveryEvidenceStore,
    val inspection: MutationRecoveryInspection,
    val receipts: LiveChangeReceiptStore,
    val resolutions: EditResolutionStore,
) {
    companion object {
        fun open(
            root: CanonicalWorkspaceRoot,
            observer: HostedChangeStorageObserver = HostedChangeStorageObserver.Logger,
        ): Refinement<HostedChangeResources, HostedChangeFailure> =
            openResources(root).observed(HostedChangeStorageStage.OPEN, observer)

        private fun openResources(
            root: CanonicalWorkspaceRoot
        ): Refinement<HostedChangeResources, HostedChangeFailure> {
            val state =
                when (
                    val result =
                        KastUserStateRoot.parse(Path.of(System.getProperty("user.home")).resolve(".kast").toString())
                ) {
                    is Refinement.Refined -> result.value
                    is Refinement.Rejected -> return Refinement.Rejected(HostedChangeFailure.StateRoot(result.failure))
                }
            val location =
                when (val result = HostedWorkspaceStateLocation.locate(state, root)) {
                    is Refinement.Refined -> result.value
                    is Refinement.Rejected -> return Refinement.Rejected(HostedChangeFailure.Location(result.failure))
                }
            val stores =
                when (val result = SqliteHostedChangeStores.open(location.mutationDatabase)) {
                    is Refinement.Refined -> result.value
                    is Refinement.Rejected -> return Refinement.Rejected(result.failure.hosted())
                }
            return Refinement.Refined(
                HostedChangeResources(
                    location = location,
                    plans = stores.plans,
                    attempts = stores.attempts,
                    journal = stores.journal,
                    inspection = stores.inspection,
                    receipts = stores.receipts,
                    resolutions = stores.resolutions,
                )
            )
        }
    }
}
