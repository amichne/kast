package io.github.amichne.kast.protocol.wire

import io.github.amichne.kast.kernel.EvidenceBasis
import io.github.amichne.kast.protocol.contract.ImpactSemanticBasisDocument
import io.github.amichne.kast.protocol.contract.OperationResult
import io.github.amichne.kast.protocol.contract.QueryRunResult
import io.github.amichne.kast.protocol.contract.SourceReadResult
import io.github.amichne.kast.protocol.contract.SourceSnapshotContextDocument
import io.github.amichne.kast.protocol.contract.isEvidence

/** Repeated snapshot evidence must preserve the exact admitted envelope, not just its shape. */
internal fun OperationResult.retainsEvidenceBasis(basis: EvidenceBasis): Boolean =
    when (this) {
        is QueryRunResult ->
            relationObservations.values.all { relation ->
                relation.callbackObservations.values.all { matchesEnvelopeBasis(it.basis, basis) } &&
                    relation.callableObservations.values.all { matchesEnvelopeBasis(it.basis, basis) }
            } &&
                walkObservations.values.all { walk ->
                    walk.callbackObservations.values.all { matchesEnvelopeBasis(it.observation.basis, basis) } &&
                        walk.callableObservations.values.all { matchesEnvelopeBasis(it.observation.basis, basis) }
                }
        is SourceReadResult ->
            when (val context = snapshot.context) {
                is SourceSnapshotContextDocument.Published ->
                    basis is EvidenceBasis.Published && context.generation == basis.generation
                is SourceSnapshotContextDocument.Live ->
                    basis is EvidenceBasis.Live &&
                        context.evidence == basis.evidence &&
                        snapshot.canonicalRoot.value == basis.evidence.workspaceRoot
            }
        else -> true
    }

private fun matchesEnvelopeBasis(observed: ImpactSemanticBasisDocument, expected: EvidenceBasis): Boolean =
    when (observed) {
        // A generation-only envelope cannot establish the workspace of a published callback frame.
        is ImpactSemanticBasisDocument.Published -> false
        is ImpactSemanticBasisDocument.Live ->
            when (expected) {
                is EvidenceBasis.Published -> false
                is EvidenceBasis.Live -> observed.isEvidence(expected.evidence)
            }
    }
