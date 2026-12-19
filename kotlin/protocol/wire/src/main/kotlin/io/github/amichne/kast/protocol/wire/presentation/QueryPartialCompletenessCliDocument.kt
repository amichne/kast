@file:OptIn(kotlinx.serialization.ExperimentalSerializationApi::class)

package io.github.amichne.kast.protocol.wire.presentation

import io.github.amichne.kast.protocol.contract.QueryLimitationDocument
import kotlinx.serialization.EncodeDefault
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable

/**
 * The completeness of a partial page, in the public shape: [state] is always partial, and [gaps] names each limitation
 * of the answer. A partial page lists confirmed rows only, so it never proves that a row is absent.
 */
@Serializable
internal data class QueryPartialCompletenessCliDocument(
    @EncodeDefault(EncodeDefault.Mode.ALWAYS)
    val state: QueryPartialStateCliDocument = QueryPartialStateCliDocument.PARTIAL,
    val gaps: List<@Serializable(with = QueryLimitationCliSerializer::class) QueryLimitationDocument>,
    @EncodeDefault(EncodeDefault.Mode.ALWAYS) val absence: QueryCompletionAbsence = QueryCompletionAbsence.NOT_PROVEN,
) {
    init {
        require(gaps.isNotEmpty()) { "A partial page names at least one gap" }
    }
}

/** The state of a partial page. A complete page has no completeness object: its status is complete. */
@Serializable
internal enum class QueryPartialStateCliDocument {
    @SerialName("partial") PARTIAL
}
