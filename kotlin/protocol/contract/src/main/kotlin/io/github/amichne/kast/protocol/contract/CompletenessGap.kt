package io.github.amichne.kast.protocol.contract

import kotlinx.serialization.Serializable

/**
 * What keeps an answer from proving every row. Every JSON answer names its gaps with these values, in this declaration
 * order. An unknown count is a gap, as a nonzero count is.
 */
@Serializable
enum class CompletenessGap {
    NOT_EXHAUSTIVE,
    FAILURES,
    OMISSIONS,
    EVIDENCE_INCOMPLETE,
    /**
     * A reply was partial, or Kast rejected its completion and kept the rows it proved, so it proves only the rows it
     * lists. A cause, where Kast names one, says why.
     */
    PARTIAL_REPLY,
}

/** Each gap once, in declaration order: the one order that every answer uses. */
fun Collection<CompletenessGap>.canonicalGaps(): List<CompletenessGap> = CompletenessGap.entries.filter(::contains)

/** The gaps that the coverage and the evidence of one page leave, whatever the state of its reply. */
fun pageGaps(
    exhaustive: Boolean,
    failures: Int?,
    omissions: Int?,
    evidenceComplete: Boolean,
): List<CompletenessGap> = buildList {
    if (!exhaustive) add(CompletenessGap.NOT_EXHAUSTIVE)
    if (failures != 0) add(CompletenessGap.FAILURES)
    if (omissions != 0) add(CompletenessGap.OMISSIONS)
    if (!evidenceComplete) add(CompletenessGap.EVIDENCE_INCOMPLETE)
}
