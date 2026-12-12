package io.github.amichne.kast.change.verify

import io.github.amichne.kast.kernel.Refinement
import io.github.amichne.kast.symbol.contract.SymbolSelector

/** Only the reviewed selector codec may project the exact anchor of this completed verification. */
class ProjectedBodyVerification
private constructor(
    internal val verification: CompleteLiveReplaceBodyVerification,
    internal val reference: BodyExactReference,
) {
    companion object {
        @ReceiptCodec
        fun project(
            verification: CompleteLiveReplaceBodyVerification,
            encode: (SymbolSelector) -> Refinement<String, LiveReceiptFailure>,
        ): Refinement<ProjectedBodyVerification, LiveReceiptFailure> {
            val token =
                when (val result = encode(verification.freshReference)) {
                    is Refinement.Refined -> result.value
                    is Refinement.Rejected -> return result
                }
            return when (val parsed = BodyExactReference.decode(token)) {
                is Refinement.Refined -> Refinement.Refined(ProjectedBodyVerification(verification, parsed.value))
                is Refinement.Rejected -> parsed
            }
        }
    }
}
