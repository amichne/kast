package io.github.amichne.kast.relation.contract

import io.github.amichne.kast.kernel.Refinement
import io.github.amichne.kast.symbol.contract.CanonicalCompilerReceiver
import io.github.amichne.kast.symbol.contract.CanonicalCompilerSignature
import io.github.amichne.kast.symbol.contract.CompilerGroundedSymbolEvidence
import io.github.amichne.kast.symbol.contract.SymbolDiscoveryFileIdentity

/** Kast has no reviewed model of this `forEach` in this binary. It says nothing about the function itself. */
data object IterationNotReviewed

/** The Kotlin 2.4.10 implementations call the selected action within their loop. */
class ReviewedIteration
private constructor(
    val target: CompilerGroundedSymbolEvidence,
    val position: ValueArgumentPosition,
    val classDigest: DependencyClassDigest,
    val provenance: CallbackDependencyContractProvenance,
) {
    companion object {
        private const val BINARY = "4ec0293bc3751423b203f1d8493251c57c42e73eb6377a6b8560d0974ff0a6df"
        private const val BINARY_BYTES = 1_841_933L

        /** A different length proves a different binary, so a caller can skip the read that [admit] needs. */
        fun mayCover(archiveBytes: Long): Boolean = archiveBytes == BINARY_BYTES

        fun admit(
            target: CompilerGroundedSymbolEvidence,
            position: ValueArgumentPosition,
            classDigest: DependencyClassDigest,
            archive: DependencyArtifactDigest,
        ): Refinement<ReviewedIteration, IterationNotReviewed> {
            if (archive.value != BINARY || position.value != 0) return notReviewed()
            val signature = target.signature as? CanonicalCompilerSignature.Function ?: return notReviewed()
            val file = target.file as? SymbolDiscoveryFileIdentity.External ?: return notReviewed()
            if (
                signature.qualifiedIdentity.value != "kotlin.collections.forEach" ||
                    signature.contextReceivers.isNotEmpty()
            )
                return notReviewed()
            val model =
                IterationModel.entries.singleOrNull { it.matches(signature, file, classDigest) } ?: return notReviewed()
            return Refinement.Refined(
                ReviewedIteration(
                    target = target,
                    position = position,
                    classDigest = classDigest,
                    provenance = model.provenance,
                )
            )
        }

        private fun notReviewed() = Refinement.Rejected(IterationNotReviewed)
    }
}

private enum class IterationModel(
    val provenance: CallbackDependencyContractProvenance,
    val receiver: String,
    val formal: String,
    val typeParameters: Int,
    val facade: String,
    val digest: String,
) {
    INT_ARRAY(
        CallbackDependencyContractProvenance.REVIEWED_KOTLIN_2_4_10_INT_ARRAY_FOR_EACH,
        "kotlin/IntArray",
        "(kotlin/Int)->kotlin/Unit",
        0,
        "ArraysKt.class",
        "872436d952bd6216482465e7213427dde8afe9f7d57cdfd3093bb1fcaf3341eb",
    ),
    ITERABLE(
        CallbackDependencyContractProvenance.REVIEWED_KOTLIN_2_4_10_ITERABLE_FOR_EACH,
        "kotlin/collections/Iterable<T>",
        "(T)->kotlin/Unit",
        1,
        "CollectionsKt.class",
        "7f74e68459e9c8ae6c69510014b6fe0f565b9389ddbe5acb5e181dd773558878",
    );

    fun matches(
        signature: CanonicalCompilerSignature.Function,
        file: SymbolDiscoveryFileIdentity.External,
        classDigest: DependencyClassDigest,
    ): Boolean {
        if (classDigest.value != digest || !file.url.value.endsWith("!/kotlin/collections/$facade")) return false
        return (signature.receiver as? CanonicalCompilerReceiver.Present)?.type?.value == receiver &&
            signature.typeParameterCount.value == typeParameters &&
            signature.valueParameters.singleOrNull()?.value == formal
    }
}
