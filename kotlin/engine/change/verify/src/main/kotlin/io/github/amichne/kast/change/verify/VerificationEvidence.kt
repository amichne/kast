package io.github.amichne.kast.change.verify

import io.github.amichne.kast.change.apply.AppliedUnverified
import io.github.amichne.kast.change.contract.AddDeclarationChangePlan
import io.github.amichne.kast.change.contract.AddDeclarationObligation
import io.github.amichne.kast.change.contract.ChangePlan
import io.github.amichne.kast.change.contract.ChangeVerificationObligation
import io.github.amichne.kast.diagnostic.contract.DiagnosticCheckResult
import io.github.amichne.kast.kernel.Refinement
import io.github.amichne.kast.relation.contract.RelationReadResult
import io.github.amichne.kast.symbol.contract.SymbolDiscoveryFileIdentity
import io.github.amichne.kast.workspace.contract.WorkspaceSourceContentHash

sealed interface ChangeVerificationEvidence

interface CompleteChangeVerification {
    val plan: ChangePlan
    val applied: AppliedUnverified
    val resulting: DistinctResultingWorkspace
    val obligations: List<ChangeVerificationObligation>
}

/** Weaker detached G1 evidence returned by the semantic observation effect boundary. */
data class AddDeclarationVerificationEvidence(
    val source: SymbolDiscoveryFileIdentity.Workspace,
    val content: WorkspaceSourceContentHash,
    val relations: List<RelationReadResult>,
    val diagnostics: List<DiagnosticCheckResult>,
    val observedDelta: ObservedAddDeclarationDelta,
) : ChangeVerificationEvidence

data class ChangeVerificationObservationRequest(
    val plan: ChangePlan,
    val applied: AppliedUnverified,
    val resulting: DistinctResultingWorkspace,
)

enum class ChangeVerificationObservationRejection {
    RESULTING_SEMANTIC_STATE_UNAVAILABLE,
    RESULTING_GENERATION_MOVED,
    COMPILER_OBSERVATION_REJECTED,
}

sealed interface ChangeVerificationObservation {
    data class Observed(val evidence: ChangeVerificationEvidence) : ChangeVerificationObservation

    data class Rejected(val reason: ChangeVerificationObservationRejection) : ChangeVerificationObservation
}

/** Result-generation compiler observation boundary. */
fun interface ChangeVerificationObserver {
    /**
     * Proof transition: `AddDeclarationVerificationObservationRequest -> AddDeclarationVerificationObservation`.
     *
     * Observed output carries detached source, relation, diagnostic, and declaration identity evidence for G1. Expected
     * compiler-boundary failure is closed by [AddDeclarationVerificationObservationRejection]. Live platform values
     * never escape.
     */
    fun observe(request: ChangeVerificationObservationRequest): ChangeVerificationObservation
}

typealias AddDeclarationVerificationObservationRequest = ChangeVerificationObservationRequest

typealias AddDeclarationVerificationObservationRejection = ChangeVerificationObservationRejection

typealias AddDeclarationVerificationObservation = ChangeVerificationObservation

typealias AddDeclarationVerificationObserver = ChangeVerificationObserver

/** Complete proof from one applied source state through one accepted resulting semantic state. */
class CompleteAddDeclarationVerification
private constructor(
    override val plan: AddDeclarationChangePlan,
    override val applied: AppliedUnverified,
    override val resulting: DistinctResultingWorkspace,
    val evidence: AddDeclarationVerificationEvidence,
    val semanticDelta: AcceptedAddDeclarationSemanticDelta,
) : CompleteChangeVerification {
    override val obligations: List<ChangeVerificationObligation>
        get() = plan.requiredVerification.obligations

    companion object {
        /**
         * Proof transition: `(AddDeclarationChangePlan, AppliedUnverified, DistinctResultingWorkspace,
         * AddDeclarationVerificationEvidence) -> Refinement< CompleteAddDeclarationVerification,
         * Set<AddDeclarationProofFailure>>`.
         *
         * Establishes exact resulting source content, complete generation-bound relation and diagnostic coverage,
         * unchanged existing semantic relations, error-free diagnostics, accepted declaration delta, and the exhaustive
         * planned obligation set. [AddDeclarationProofFailure] is the closed expected failure. Raw platform extraction
         * is prohibited; only detached contract evidence enters this pure evaluator.
         */
        fun admit(
            plan: AddDeclarationChangePlan,
            applied: AppliedUnverified,
            resulting: DistinctResultingWorkspace,
            evidence: AddDeclarationVerificationEvidence,
        ): Refinement<CompleteAddDeclarationVerification, Set<AddDeclarationProofFailure>> {
            val failures = linkedSetOf<AddDeclarationProofFailure>()
            if (evidence.source != applied.source) {
                failures += AddDeclarationProofFailure.RESULT_SOURCE_MISMATCH
            }
            if (evidence.content != applied.postimage) {
                failures += AddDeclarationProofFailure.RESULT_SOURCE_CONTENT_MISMATCH
            }
            failures +=
                publishedAddDeclarationFailures(
                    plan = plan,
                    authority = resulting.workspace.readLease,
                    diagnosticScopes = evidence.diagnostics.map { setOf(applied.source.path) },
                    relations = evidence.relations,
                    diagnostics = evidence.diagnostics,
                )
            val semanticDelta =
                AcceptedAddDeclarationSemanticDelta.compare(
                    plan.expectedSemanticDelta,
                    evidence.observedDelta,
                )
            if (semanticDelta is Refinement.Rejected) {
                failures += AddDeclarationProofFailure.SEMANTIC_DELTA_REJECTED
            }
            if (plan.requiredVerification.obligations != AddDeclarationObligation.entries) {
                failures += AddDeclarationProofFailure.OBLIGATION_SET_MISMATCH
            }
            if (failures.isNotEmpty()) return Refinement.Rejected(failures)
            return when (semanticDelta) {
                is Refinement.Rejected -> Refinement.Rejected(setOf(AddDeclarationProofFailure.SEMANTIC_DELTA_REJECTED))
                is Refinement.Refined ->
                    Refinement.Refined(
                        CompleteAddDeclarationVerification(
                            plan,
                            applied,
                            resulting,
                            evidence,
                            semanticDelta.value,
                        )
                    )
            }
        }
    }
}
