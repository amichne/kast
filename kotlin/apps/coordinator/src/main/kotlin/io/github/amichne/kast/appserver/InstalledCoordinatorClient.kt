package io.github.amichne.kast.appserver

import io.github.amichne.kast.appserver.runtime.BrokerControlRoute
import io.github.amichne.kast.appserver.runtime.BrokerUpstreamConnectionAdmission
import io.github.amichne.kast.appserver.runtime.BrokerUpstreamFrame
import io.github.amichne.kast.appserver.runtime.BrokerUpstreamSend
import io.github.amichne.kast.appserver.runtime.connectCodexUnixWebSocket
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
    internal suspend fun incumbentStatus(command: BrokerServiceLaunchCommand): CoordinatorStatusRead {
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
        val owner: io.github.amichne.kast.appserver.protocol.ThreadBindingOwner.Installation,
        val service: BrokerServiceStateDocument.Ready,
    )

    private fun published(command: BrokerServiceLaunchCommand): Refinement<Published, WorkerControlFailure> {
        return try {
            val root = InstallationLayout.ofKastExecutable(kast.toRealPath()).version.path
            val owner =
                when (val observed = BrokerInstallationState.observe(root)) {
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
                BROKER_SERVICE_STATE_JSON.decodeFromString<BrokerServiceStateDocument>(
                    readBounded(command.readinessFile)
                )
            if (
                state !is BrokerServiceStateDocument.Ready || state.schemaVersion != BROKER_SERVICE_STATE_SCHEMA_VERSION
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
            val bytes = it.readNBytes(BrokerOperationalLimits.maximumControlStateBytes + 1)
            if (bytes.size > BrokerOperationalLimits.maximumControlStateBytes)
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
                        BrokerControlRoute.RUNTIME,
                    )
            ) {
                is BrokerUpstreamConnectionAdmission.Connected -> connected.connection
                BrokerUpstreamConnectionAdmission.Rejected ->
                    return@withTimeoutOrNull Refinement.Rejected(WorkerControlFailure.UNAVAILABLE)
            }
        try {
            val request = Json.encodeToString(CoordinatorControlRequest(CoordinatorControlAction.STATUS))
            if (connection.send(request) != BrokerUpstreamSend.SENT)
                return@withTimeoutOrNull Refinement.Rejected(WorkerControlFailure.UNAVAILABLE)
            val frame =
                connection.receive() as? BrokerUpstreamFrame.Text
                    ?: return@withTimeoutOrNull Refinement.Rejected(WorkerControlFailure.UNAVAILABLE)
            CoordinatorStatusSnapshot.decode(frame.message)
        } finally {
            withContext(kotlinx.coroutines.NonCancellable) { connection.close() }
        }
    } ?: Refinement.Rejected(WorkerControlFailure.DEADLINE_EXCEEDED)
