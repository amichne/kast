package io.github.amichne.kast.coordinator

import io.github.amichne.kast.coordinator.runtime.CoordinatorUpstreamConnection
import io.github.amichne.kast.coordinator.runtime.CoordinatorUpstreamFrame
import io.github.amichne.kast.coordinator.runtime.CoordinatorUpstreamSend
import io.github.amichne.kast.kernel.Refinement
import kotlinx.serialization.SerializationException

/** Sends one management request and admits its single reply; an unobserved reply is never retried. */
internal suspend fun exchangeDaemonManagement(
    connection: CoordinatorUpstreamConnection,
    request: DaemonManagementRequest,
): Refinement<DaemonManagementResponse, DaemonManagementRejection> {
    if (
        connection.send(DaemonManagementProtocol.json.encodeToString(DaemonManagementRequest.serializer(), request)) !=
            CoordinatorUpstreamSend.SENT
    )
        return Refinement.Rejected(DaemonManagementRejection.Protocol(DaemonManagementFailure.OUTCOME_UNOBSERVED))
    val frame = connection.receive()
    if (frame !is CoordinatorUpstreamFrame.Text)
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
