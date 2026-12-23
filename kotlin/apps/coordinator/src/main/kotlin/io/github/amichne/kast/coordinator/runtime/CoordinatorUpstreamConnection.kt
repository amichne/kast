package io.github.amichne.kast.coordinator.runtime

internal sealed interface CoordinatorUpstreamFrame {
    data class Text(val message: String) : CoordinatorUpstreamFrame

    data object Closed : CoordinatorUpstreamFrame

    data object Rejected : CoordinatorUpstreamFrame
}

internal enum class CoordinatorUpstreamSend {
    SENT,
    REJECTED,
}

internal interface CoordinatorUpstreamConnection {
    suspend fun send(message: String): CoordinatorUpstreamSend

    suspend fun receive(): CoordinatorUpstreamFrame

    suspend fun close()
}

internal sealed interface CoordinatorUpstreamConnectionAdmission {
    data class Connected(val connection: CoordinatorUpstreamConnection) : CoordinatorUpstreamConnectionAdmission

    data object Rejected : CoordinatorUpstreamConnectionAdmission
}
