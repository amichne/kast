package io.github.amichne.kast.coordinator

import io.github.amichne.kast.coordinator.runtime.CoordinatorControlRoute
import io.github.amichne.kast.coordinator.runtime.CoordinatorUpstreamConnectionAdmission
import io.github.amichne.kast.coordinator.runtime.CoordinatorUpstreamFrame
import io.github.amichne.kast.coordinator.runtime.CoordinatorUpstreamSend
import io.github.amichne.kast.coordinator.runtime.connectCodexUnixWebSocket
import io.github.amichne.kast.kernel.Refinement
import io.github.amichne.kast.protocol.registry.OperationExecutionBudget
import java.nio.file.Path
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json

internal suspend fun readCoordinatorStatus(socket: Path): Refinement<CoordinatorStatusSnapshot, WorkerControlFailure> =
    withTimeoutOrNull(OperationExecutionBudget.LOCAL_QUALIFICATION.value) {
        val connection =
            when (
                val connected =
                    connectCodexUnixWebSocket(
                        socket,
                        CoordinatorStatusProtocol.maximumMessageBytes,
                        OperationExecutionBudget.LOCAL_QUALIFICATION.value,
                        CoordinatorControlRoute.RUNTIME,
                    )
            ) {
                is CoordinatorUpstreamConnectionAdmission.Connected -> connected.connection
                CoordinatorUpstreamConnectionAdmission.Rejected ->
                    return@withTimeoutOrNull Refinement.Rejected(WorkerControlFailure.UNAVAILABLE)
            }
        try {
            val request = Json.encodeToString(CoordinatorControlRequest(CoordinatorControlAction.STATUS))
            if (connection.send(request) != CoordinatorUpstreamSend.SENT)
                return@withTimeoutOrNull Refinement.Rejected(WorkerControlFailure.UNAVAILABLE)
            val frame =
                connection.receive() as? CoordinatorUpstreamFrame.Text
                    ?: return@withTimeoutOrNull Refinement.Rejected(WorkerControlFailure.UNAVAILABLE)
            CoordinatorStatusSnapshot.decode(frame.message)
        } finally {
            withContext(kotlinx.coroutines.NonCancellable) { connection.close() }
        }
    } ?: Refinement.Rejected(WorkerControlFailure.DEADLINE_EXCEEDED)
