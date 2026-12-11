package io.github.amichne.kast.runtime.hosted.packs

import io.github.amichne.kast.kernel.Refinement
import io.github.amichne.kast.protocol.contract.AdmittedCallbackEffectPacks
import io.github.amichne.kast.protocol.contract.CallbackEffectPackIngress
import io.github.amichne.kast.protocol.contract.QueryAppliedCallbackEffectPackDocument
import io.github.amichne.kast.protocol.contract.QueryCallbackEffectPackFailureDocument
import io.github.amichne.kast.protocol.contract.QueryCompletionDocument
import io.github.amichne.kast.protocol.contract.QueryRunRejection
import io.github.amichne.kast.protocol.contract.QueryRunRequest
import java.nio.file.Path

/**
 * Loads the packs a run selects before any semantic work. A run without a selection reads no pack file and keeps the
 * static basis; a pack failure rejects the run before execution.
 */
internal fun QueryRunRequest.admitCallbackEffectPacks(
    workspaceRoot: Path
): Refinement<QueryRunRequest, QueryRunRejection> =
    when (this) {
        is QueryRunRequest.Run ->
            when (val selected = packs) {
                null -> Refinement.Refined(this)
                else ->
                    when (
                        val loaded =
                            CallbackEffectPackIngress.load(
                                HostedCallbackEffectPackFiles(workspaceRoot),
                                selected.selection(),
                            )
                    ) {
                        is Refinement.Refined ->
                            Refinement.Refined(copy(completionBasis = completionBasis.union(loaded.value.basis())))
                        is Refinement.Rejected ->
                            Refinement.Rejected(
                                QueryRunRejection.CallbackEffectPackRejected(
                                    QueryCallbackEffectPackFailureDocument.from(loaded.failure)
                                )
                            )
                    }
            }
        is QueryRunRequest.Resume,
        is QueryRunRequest.ReadResult -> Refinement.Refined(this)
    }

/** Every applied pack is named in the basis; the rules that changed the answer are recorded where they apply. */
private fun AdmittedCallbackEffectPacks.basis(): QueryCompletionDocument =
    QueryCompletionDocument.declaredEffects(packs.map { QueryAppliedCallbackEffectPackDocument.from(it, emptySet()) })
