package io.github.amichne.kast.query.protocol

import io.github.amichne.kast.protocol.contract.QueryRunRequest
import io.github.amichne.kast.workspace.contract.SemanticReadAuthority

/**
 * A run that reads retained results inherits their completion bases, so an answer built from a pack-qualified result
 * stays pack-qualified. An unavailable input contributes nothing here; plan admission rejects it.
 */
internal fun QueryRunRequest.Run.withRetainedCompletionBases(
    state: QueryStateStore,
    lease: SemanticReadAuthority,
): QueryRunRequest.Run {
    val inherited =
        resultInputs().fold(completionBasis) { basis, source ->
            when (val restored = state.restoreResult(source.reference, lease)) {
                is QueryResultRestoration.Restored -> basis.union(restored.request.completionBasis)
                QueryResultRestoration.Unavailable,
                QueryResultRestoration.StaleBasis -> basis
            }
        }
    return if (inherited == completionBasis) this else copy(completionBasis = inherited)
}
