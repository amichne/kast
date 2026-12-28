package io.github.amichne.kast.query.protocol

import io.github.amichne.kast.protocol.contract.QueryRunRequest
import io.github.amichne.kast.workspace.contract.SemanticReadAuthority

/**
 * A run that reads retained results inherits their completion bases, so an answer built from a result that applied
 * declared effect sets keeps those sets, with the rules that result used. An unavailable input contributes nothing
 * here; plan admission rejects it.
 */
internal fun QueryRunRequest.Run.withRetainedCompletionBases(
    state: QueryStateStore,
    lease: SemanticReadAuthority,
    owner: QueryInputOwner,
): QueryRunRequest.Run {
    val inherited =
        resultInputs().fold(completionBasis) { basis, source ->
            when (val restored = owner.restore(state, source.reference, lease)) {
                // The retained basis names its declared effect sets; the rules its evidence used are read from that
                // evidence.
                is QueryResultRestoration.Restored ->
                    basis.union(restored.request.completionBasis.withRuleUses(restored.result.declaredRuleUses()))
                QueryResultRestoration.Unavailable,
                QueryResultRestoration.StaleBasis -> basis
            }
        }
    return if (inherited == completionBasis) this else copy(completionBasis = inherited)
}
