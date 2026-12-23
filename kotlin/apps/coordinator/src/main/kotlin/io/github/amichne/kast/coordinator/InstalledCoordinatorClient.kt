package io.github.amichne.kast.coordinator

import io.github.amichne.kast.coordinator.runtime.CoordinatorControlRoute
import io.github.amichne.kast.coordinator.runtime.CoordinatorUpstreamConnectionAdmission
import io.github.amichne.kast.coordinator.runtime.CoordinatorUpstreamFrame
import io.github.amichne.kast.coordinator.runtime.CoordinatorUpstreamSend
import io.github.amichne.kast.coordinator.runtime.connectCodexUnixWebSocket
import io.github.amichne.kast.distribution.contract.InstallationLayout
import io.github.amichne.kast.kernel.Refinement
import io.github.amichne.kast.protocol.registry.OperationExecutionBudget
import java.nio.file.Path
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json

/** Read-only client for the coordinator's own identity and host attachment. */
internal class InstalledCoordinatorClient(private val kast: Path) {
    /** Configuration reconciliation must inspect the proven incumbent even when desired configuration changed. */
    internal suspend fun incumbentStatus(command: CoordinatorServiceLaunchCommand): CoordinatorStatusRead {
        val publication =
            when (val read = published(command)) {
                is Refinement.Refined -> read.value
                is Refinement.Rejected -> return CoordinatorStatusRead.Rejected(read.failure)
            }
        return when (val observed = readCoordinatorStatus(command.publicSocket)) {
            is Refinement.Rejected -> CoordinatorStatusRead.Rejected(observed.failure)
            is Refinement.Refined ->
                if (observed.value.belongsTo(publication.owner, publication.service))
                    CoordinatorStatusRead.Observed(observed.value, publication.service)
                else CoordinatorStatusRead.Rejected(WorkerControlFailure.IDENTITY_REJECTED)
        }
    }

    private class Published(
        val owner: io.github.amichne.kast.coordinator.protocol.ThreadBindingOwner.Installation,
        val service: CoordinatorServiceStateDocument.Ready,
    )

    private fun published(command: CoordinatorServiceLaunchCommand): Refinement<Published, WorkerControlFailure> {
        return try {
            val root = InstallationLayout.ofKastExecutable(kast.toRealPath()).version.path
            val owner =
                when (val observed = CoordinatorInstallationState.observe(root)) {
                    is Refinement.Refined -> observed.value
                    is Refinement.Rejected ->
                        return Refinement.Rejected(
                            if (observed.failure == InstallationStateFailure.EPOCH_ABSENT)
                                WorkerControlFailure.UNAVAILABLE
                            else if (observed.failure == InstallationStateFailure.PAYLOAD_LIMIT_EXCEEDED)
                                WorkerControlFailure.PAYLOAD_LIMIT_EXCEEDED
                            else WorkerControlFailure.IDENTITY_REJECTED
                        )
                }
            val state =
                COORDINATOR_SERVICE_STATE_JSON.decodeFromString<CoordinatorServiceStateDocument>(
                    readBounded(command.readinessFile)
                )
            if (
                state !is CoordinatorServiceStateDocument.Ready ||
                    state.schemaVersion != COORDINATOR_SERVICE_STATE_SCHEMA_VERSION
            )
                Refinement.Rejected(WorkerControlFailure.UNAVAILABLE)
            else Refinement.Refined(Published(owner, state))
        } catch (_: Exception) {
            Refinement.Rejected(WorkerControlFailure.UNAVAILABLE)
        }
    }

    private fun readBounded(path: Path): String {
        if (!java.nio.file.Files.isRegularFile(path, java.nio.file.LinkOption.NOFOLLOW_LINKS))
            throw java.io.IOException("state rejected")
        return java.nio.file.Files.newInputStream(path, java.nio.file.LinkOption.NOFOLLOW_LINKS).use {
            val bytes = it.readNBytes(CoordinatorOperationalLimits.maximumControlStateBytes + 1)
            if (bytes.size > CoordinatorOperationalLimits.maximumControlStateBytes)
                throw java.io.IOException("state rejected")
            bytes.toString(Charsets.UTF_8)
        }
    }
}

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
