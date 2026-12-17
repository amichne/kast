package io.github.amichne.kast.appserver

import io.github.amichne.kast.appserver.runtime.BrokerUpstreamConnection
import io.github.amichne.kast.appserver.runtime.BrokerUpstreamFrame
import io.github.amichne.kast.appserver.runtime.BrokerUpstreamSend
import io.github.amichne.kast.kernel.Refinement
import kotlinx.serialization.SerializationException

/** Sends one management request and admits its single reply; an unobserved reply is never retried. */
internal suspend fun exchangeDaemonManagement(
    connection: BrokerUpstreamConnection,
    request: DaemonManagementRequest,
): Refinement<DaemonManagementResponse, DaemonManagementRejection> {
    if (
        connection.send(DaemonManagementProtocol.json.encodeToString(DaemonManagementRequest.serializer(), request)) !=
            BrokerUpstreamSend.SENT
    )
        return Refinement.Rejected(DaemonManagementRejection.Protocol(DaemonManagementFailure.OUTCOME_UNOBSERVED))
    val frame = connection.receive()
    if (frame !is BrokerUpstreamFrame.Text)
        return Refinement.Rejected(DaemonManagementRejection.Protocol(DaemonManagementFailure.OUTCOME_UNOBSERVED))
    val response =
        try {
            DaemonManagementProtocol.json.decodeFromString<DaemonManagementResponse>(frame.message)
        } catch (_: SerializationException) {
            return Refinement.Rejected(DaemonManagementRejection.Protocol(DaemonManagementFailure.RESPONSE_REJECTED))
        }
    return if (response is DaemonManagementResponse.Rejected) Refinement.Rejected(response.reason)
    else Refinement.Refined(response)
}
