@file:OptIn(kotlinx.serialization.ExperimentalSerializationApi::class)

package io.github.amichne.kast.protocol.wire.presentation

import io.github.amichne.kast.protocol.contract.CompletenessGap
import kotlinx.serialization.EncodeDefault
import kotlinx.serialization.Serializable

/**
 * The completeness of a partial page, in the public shape: [state] is always partial, and [gaps] names each gap of the
 * answer in the vocabulary of every other answer. The exact limitations stay in the qualification. A partial page lists
 * confirmed rows only, so it never proves that a row is absent.
 */
@Serializable
internal data class QueryPartialCompletenessCliDocument(
    @EncodeDefault(EncodeDefault.Mode.ALWAYS)
    val state: QueryPartialStateCliDocument = QueryPartialStateCliDocument.PARTIAL,
    val gaps: List<CompletenessGap>,
    @EncodeDefault(EncodeDefault.Mode.ALWAYS) val absence: QueryCompletionAbsence = QueryCompletionAbsence.NOT_PROVEN,
) {
    init {
        require(gaps.isNotEmpty()) { "A partial page names at least one gap" }
    }
}

/** The state of a partial page. A complete page has no completeness object: its status is complete. */
@Serializable
internal enum class QueryPartialStateCliDocument {
    PARTIAL
}
