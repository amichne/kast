package io.github.amichne.kast.query.protocol

import io.github.amichne.kast.protocol.contract.QueryRunRequest
import io.github.amichne.kast.workspace.contract.SemanticReadAuthority

/**
 * A run that reads retained results inherits their completion bases. So an answer built from a result keeps the
 * declared effect sets of that result, with the rules that it used, and is no stronger than its weakest callback
 * evidence. An unavailable input contributes nothing here; plan admission rejects it.
 */
internal fun QueryRunRequest.Run.withRetainedCompletionBases(
    state: QueryStateStore,
    lease: SemanticReadAuthority,
    owner: QueryInputOwner,
): QueryRunRequest.Run {
    val inherited =
        resultInputs().fold(completionBasis) { basis, source ->
            when (val restored = owner.restore(state, source.reference, lease)) {
                // The retained basis names the declared effect sets and what its own inputs used. What this result used
                // is read from its evidence.
                is QueryResultRestoration.Restored ->
                    basis.union(
                        restored.request.completionBasis.withCallbackEvidence(restored.result.callbackEvidence())
                    )
                QueryResultRestoration.Unavailable,
                QueryResultRestoration.StaleBasis -> basis
            }
        }
    return if (inherited == completionBasis) this else copy(completionBasis = inherited)
}
