package io.github.amichne.kast.appserver.runtime

internal sealed interface BrokerUpstreamFrame {
    data class Text(val message: String) : BrokerUpstreamFrame

    data object Closed : BrokerUpstreamFrame

    data object Rejected : BrokerUpstreamFrame
}

internal enum class BrokerUpstreamSend {
    SENT,
    REJECTED,
}

internal interface BrokerUpstreamConnection {
    suspend fun send(message: String): BrokerUpstreamSend

    suspend fun receive(): BrokerUpstreamFrame

    suspend fun close()
}

internal sealed interface BrokerUpstreamConnectionAdmission {
    data class Connected(val connection: BrokerUpstreamConnection) : BrokerUpstreamConnectionAdmission

    data object Rejected : BrokerUpstreamConnectionAdmission
}
