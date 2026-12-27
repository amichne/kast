package io.github.amichne.kast.protocol.contract

import io.github.amichne.kast.kernel.Refinement
import kotlinx.serialization.Serializable

enum class ProtocolOffsetFailure {
    NEGATIVE
}

/** One non-negative source offset admitted at the public transport boundary. */
@JvmInline
@Serializable(with = ProtocolOffsetSerializer::class)
value class ProtocolOffset private constructor(val value: Int) {
    companion object {
        /**
         * Proof transition: `Int -> Refinement<ProtocolOffset, ProtocolOffsetFailure>`.
         *
         * Establishes a non-negative source offset. [ProtocolOffsetFailure] is the closed expected failure. Raw
         * extraction is permitted only at the compiler or text-search adapter.
         */
        fun parse(raw: Int): Refinement<ProtocolOffset, ProtocolOffsetFailure> =
            if (raw < 0) {
                Refinement.Rejected(ProtocolOffsetFailure.NEGATIVE)
            } else {
                Refinement.Refined(ProtocolOffset(raw))
            }
    }
}

internal object ProtocolOffsetSerializer :
    RefiningIntSerializer<ProtocolOffset>(
        serialName = "io.github.amichne.kast.protocol.contract.ProtocolOffset",
        minimum = 0,
    ) {
    override fun raw(value: ProtocolOffset): Int = value.value

    override fun refine(raw: Int): Refinement<ProtocolOffset, *> = ProtocolOffset.parse(raw)
}

enum class SourceRangeDocumentFailure {
    EMPTY_OR_REVERSED
}

/** One non-empty, half-open source range. */
@ConsistentCopyVisibility
data class SourceRangeDocument
private constructor(
    val startInclusive: ProtocolOffset,
    val endExclusive: ProtocolOffset,
) {
    companion object {
        /**
         * Proof transition: `(ProtocolOffset, ProtocolOffset) -> Refinement<SourceRangeDocument,
         * SourceRangeDocumentFailure>`.
         *
         * Establishes a non-empty half-open source range. The closed expected failure is [SourceRangeDocumentFailure].
         * Raw offsets may be extracted only at a compiler, search, or presentation boundary.
         */
        fun create(
            startInclusive: ProtocolOffset,
            endExclusive: ProtocolOffset,
        ): Refinement<SourceRangeDocument, SourceRangeDocumentFailure> =
            if (endExclusive.value <= startInclusive.value) {
                Refinement.Rejected(SourceRangeDocumentFailure.EMPTY_OR_REVERSED)
            } else {
                Refinement.Refined(SourceRangeDocument(startInclusive, endExclusive))
            }
    }
}
