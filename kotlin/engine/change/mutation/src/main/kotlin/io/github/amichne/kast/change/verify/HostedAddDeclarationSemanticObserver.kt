package io.github.amichne.kast.change.verify

import io.github.amichne.kast.kernel.Refinement
import io.github.amichne.kast.symbol.contract.CompilerGroundedSymbolEvidence
import io.github.amichne.kast.symbol.contract.SymbolSelector

data class HostedAddDeclarationSemanticEvidence(
    val anchor: SymbolSelector,
    val delta: ObservedAddDeclarationDelta,
    val introduced: IntroducedDeclarations,
)

enum class CompilerReobservedMutationAnchorFailure {
    FILE_MISMATCH,
    NAME_MISMATCH,
    START_OFFSET_MISMATCH,
    COMPILER_EVIDENCE_MISMATCH,
}

/** Live K2 evidence for the mutation anchor, proven equivalent to its prior compiler meaning. */
class CompilerReobservedMutationAnchor private constructor(val evidence: CompilerGroundedSymbolEvidence) {
    companion object {
        fun admit(
            prior: CompilerGroundedSymbolEvidence,
            current: CompilerGroundedSymbolEvidence,
        ): Refinement<CompilerReobservedMutationAnchor, CompilerReobservedMutationAnchorFailure> {
            if (current.file != prior.file) {
                return Refinement.Rejected(CompilerReobservedMutationAnchorFailure.FILE_MISMATCH)
            }
            if (current.name != prior.name) {
                return Refinement.Rejected(CompilerReobservedMutationAnchorFailure.NAME_MISMATCH)
            }
            if (current.range.startInclusive != prior.range.startInclusive) {
                return Refinement.Rejected(CompilerReobservedMutationAnchorFailure.START_OFFSET_MISMATCH)
            }
            val sameSignature =
                current.signature == prior.signature && current.compilerIdentity == prior.compilerIdentity
            if (current.qualifiedIdentity != prior.qualifiedIdentity || current.kind != prior.kind || !sameSignature) {
                return Refinement.Rejected(CompilerReobservedMutationAnchorFailure.COMPILER_EVIDENCE_MISMATCH)
            }
            return Refinement.Refined(CompilerReobservedMutationAnchor(current))
        }
    }
}

enum class HostedAddDeclarationSemanticObservationFailure {
    PROJECT_UNAVAILABLE,
    ROOT_OR_GENERATION_MISMATCH,
    TARGET_UNAVAILABLE,
    DECLARATION_MISSING_OR_AMBIGUOUS,
    EVIDENCE_REJECTED,
}

sealed interface HostedAddDeclarationSemanticObservation {
    data class Observed(val evidence: HostedAddDeclarationSemanticEvidence) : HostedAddDeclarationSemanticObservation

    data class Rejected(val failure: HostedAddDeclarationSemanticObservationFailure) :
        HostedAddDeclarationSemanticObservation
}
