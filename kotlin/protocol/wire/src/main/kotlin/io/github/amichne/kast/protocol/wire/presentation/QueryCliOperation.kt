package io.github.amichne.kast.protocol.wire.presentation

import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable

@Serializable
internal enum class QueryCliOperation {
    @SerialName("query.run") RUN
}

@Serializable
internal enum class QueryCompleteCliStatus {
    COMPLETE
}

@Serializable
internal enum class QueryQualifiedCliStatus {
    PARTIAL
}

@Serializable
internal enum class QueryRejectedCliStatus {
    REJECTED
}
