@file:OptIn(kotlinx.serialization.ExperimentalSerializationApi::class)

package io.github.amichne.kast.protocol.wire.presentation

import kotlinx.serialization.EncodeDefault
import kotlinx.serialization.Serializable

/** The field that a refused request sets before it is sent again. */
@Serializable
internal data class QueryCompletionRerunCliDocument(
    @EncodeDefault(EncodeDefault.Mode.ALWAYS)
    val acceptedCompleteness: QueryCompletionAcceptedCliDocument = QueryCompletionAcceptedCliDocument.PARTIAL
)

/** The public value of `acceptedCompleteness` that a refused request sends next. */
@Serializable
internal enum class QueryCompletionAcceptedCliDocument {
    PARTIAL
}
