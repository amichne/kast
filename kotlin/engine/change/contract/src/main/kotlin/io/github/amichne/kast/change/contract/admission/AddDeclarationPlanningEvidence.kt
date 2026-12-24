@file:OptIn(io.github.amichne.kast.evidence.read.EvidenceCodec::class)

package io.github.amichne.kast.change.contract

import io.github.amichne.kast.diagnostic.contract.DiagnosticCheckResult
import io.github.amichne.kast.evidence.read.CanonicalMaterial
import io.github.amichne.kast.kernel.Refinement
import io.github.amichne.kast.symbol.contract.SymbolDiscoveryFileIdentity
import io.github.amichne.kast.symbol.contract.SymbolSelector
import kotlinx.serialization.Serializable
import kotlinx.serialization.Transient

@JvmInline value class ChangePlanningEvidenceFingerprint internal constructor(val value: String)

/**
 * Complete, normalized detached evidence for one exact editable target.
 *
 * The retained variants carry their exact coverage proofs. No Boolean completion flag or reconstructed absence can
 * enter a plan.
 *
 * The evidence holds no list of the uses of the target. The number of uses has no limit, and the added declaration can
 * itself use the target, so such a list proves nothing about the edit. The read of the added declaration after the
 * write proves that each earlier reference keeps its declaration.
 */
class CompleteChangePlanningEvidence
private constructor(
    val diagnostics: List<DiagnosticCheckResult.Complete>,
    val fingerprint: ChangePlanningEvidenceFingerprint,
) {
    companion object {

        /** Normalizes semantic evidence only; a selector alone never admits an editable target. */
        internal fun admit(
            selector: SymbolSelector,
            targetFile: SymbolDiscoveryFileIdentity.Workspace,
            evidence: AddDeclarationPlanningEvidenceInput,
        ): Refinement<CompleteChangePlanningEvidence, ChangePlanningFailure> {
            if (evidence.diagnostics.isEmpty()) {
                return Refinement.Rejected(ChangePlanningFailure.DIAGNOSTIC_EVIDENCE_REQUIRED)
            }
            val diagnostics =
                evidence.diagnostics.map { result ->
                    result as? DiagnosticCheckResult.Complete
                        ?: return Refinement.Rejected(ChangePlanningFailure.DIAGNOSTIC_EVIDENCE_INCOMPLETE)
                }
            if (diagnostics.any { it.batch.scope.lease != selector.lease }) {
                return Refinement.Rejected(ChangePlanningFailure.EVIDENCE_LEASE_MISMATCH)
            }
            if (
                diagnostics.any { result ->
                    result.batch.scope.files.none { file -> file.value == targetFile.path.value }
                }
            ) {
                return Refinement.Rejected(ChangePlanningFailure.EVIDENCE_TARGET_MISMATCH)
            }
            val normalizedDiagnostics = diagnostics.sortedBy(::diagnosticProjection)
            val canonical = CanonicalMaterial.build {
                normalizedDiagnostics.forEach { utf16Field(diagnosticProjection(it).material) }
            }
            return Refinement.Refined(
                CompleteChangePlanningEvidence(
                    normalizedDiagnostics,
                    ChangePlanningEvidenceFingerprint(canonical.sha256Hex()),
                )
            )
        }
    }
}

typealias CompleteAddDeclarationPlanningEvidence = CompleteChangePlanningEvidence

/**
 * Canonical, restart-safe projection of every proof admitted by AddDeclaration planning.
 *
 * [relations] and [traversals] are empty in each plan that this build makes. Only the stored plan or receipt of an
 * earlier build holds them.
 */
@Serializable
data class DurableAddDeclarationPlanningEvidence
internal constructor(
    val relations: List<DurableAddDeclarationRelationEvidence>,
    val traversals: List<ChangePlanningEvidenceProjection>,
    val diagnostics: List<ChangePlanningEvidenceProjection>,
    val fingerprint: ChangePlanningEvidenceFingerprintDocument,
    @Transient
    internal val relationDigestSemantics: StableRelationEvidenceSemantics = StableRelationEvidenceSemantics.SEMANTIC_V2,
) {
    companion object {
        /** Detaches complete compiler-grounded read evidence; it grants no read or write authority. */
        fun capture(
            selector: SymbolSelector,
            targetFile: SymbolDiscoveryFileIdentity.Workspace,
            evidence: AddDeclarationPlanningEvidenceInput,
        ): Refinement<DurableAddDeclarationPlanningEvidence, ChangePlanningFailure> =
            when (val admitted = CompleteChangePlanningEvidence.admit(selector, targetFile, evidence)) {
                is Refinement.Refined -> Refinement.Refined(from(admitted.value))
                is Refinement.Rejected -> admitted
            }

        internal fun from(evidence: CompleteChangePlanningEvidence): DurableAddDeclarationPlanningEvidence =
            DurableAddDeclarationPlanningEvidence(
                relations = emptyList(),
                traversals = emptyList(),
                diagnostics =
                    evidence.diagnostics.map { result ->
                        diagnosticProjection(result)
                    },
                fingerprint = ChangePlanningEvidenceFingerprintDocument(evidence.fingerprint.value),
            )

        /** Restores canonical current-format historical evidence without admitting a semantic read. */
        fun restoreHistorical(
            evidence: DurableAddDeclarationPlanningEvidence
        ): Refinement<DurableAddDeclarationPlanningEvidence, DurablePlanningEvidenceFailure> =
            restore(
                relations = evidence.relations,
                traversals = evidence.traversals,
                diagnostics = evidence.diagnostics,
                fingerprint = evidence.fingerprint,
            )

        internal fun restore(
            relations: List<DurableAddDeclarationRelationEvidence>,
            traversals: List<ChangePlanningEvidenceProjection>,
            diagnostics: List<ChangePlanningEvidenceProjection>,
            fingerprint: ChangePlanningEvidenceFingerprintDocument,
            relationDigestSemantics: StableRelationEvidenceSemantics = StableRelationEvidenceSemantics.SEMANTIC_V2,
        ): Refinement<DurableAddDeclarationPlanningEvidence, DurablePlanningEvidenceFailure> {
            if (relations.isEmpty() != traversals.isEmpty() || diagnostics.isEmpty()) {
                return Refinement.Rejected(DurablePlanningEvidenceFailure.INCOMPLETE)
            }
            val relationProjections = relations.map { it.projection }
            val traversalProjections = traversals
            val diagnosticProjections = diagnostics
            if (
                listOf(relationProjections, traversalProjections, diagnosticProjections).any { projections ->
                    projections.any(ChangePlanningEvidenceProjection::isBlank)
                } || relations.any { !SHA_256.matches(it.stableDigest.value) } || !SHA_256.matches(fingerprint.value)
            ) {
                return Refinement.Rejected(DurablePlanningEvidenceFailure.MALFORMED)
            }
            if (
                relationProjections != relationProjections.sorted() ||
                    traversalProjections != traversalProjections.sorted() ||
                    diagnosticProjections != diagnosticProjections.sorted()
            ) {
                return Refinement.Rejected(DurablePlanningEvidenceFailure.NOT_CANONICAL)
            }
            val canonical = CanonicalMaterial.build {
                relationProjections.forEach { utf16Field(it.material) }
                traversalProjections.forEach { utf16Field(it.material) }
                diagnosticProjections.forEach { utf16Field(it.material) }
            }
            if (canonical.sha256Hex() != fingerprint.value) {
                return Refinement.Rejected(DurablePlanningEvidenceFailure.FINGERPRINT_MISMATCH)
            }
            return Refinement.Refined(
                DurableAddDeclarationPlanningEvidence(
                    relations,
                    traversals,
                    diagnostics,
                    fingerprint,
                    relationDigestSemantics,
                )
            )
        }
    }
}

@Serializable @JvmInline value class ChangePlanningEvidenceFingerprintDocument internal constructor(val value: String)

enum class DurablePlanningEvidenceFailure {
    INCOMPLETE,
    MALFORMED,
    NOT_CANONICAL,
    FINGERPRINT_MISMATCH,
}

internal enum class StableRelationEvidenceSemantics {
    GENERATION_BOUND_V1,
    SEMANTIC_V2,
}

private val SHA_256 = Regex("[0-9a-f]{64}")

internal fun StringBuilder.appendPlanningField(value: String) {
    append(value.length)
    append(':')
    append(value)
}
