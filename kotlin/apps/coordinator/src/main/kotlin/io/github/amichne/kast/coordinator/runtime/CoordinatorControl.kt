package io.github.amichne.kast.coordinator.runtime

import io.github.amichne.kast.coordinator.CoordinatorControlAction
import io.github.amichne.kast.coordinator.CoordinatorControlRequest
import io.github.amichne.kast.coordinator.CoordinatorExecution
import io.github.amichne.kast.coordinator.CoordinatorOperationalLimits
import io.github.amichne.kast.coordinator.CoordinatorServiceGeneration
import io.github.amichne.kast.coordinator.CoordinatorServiceState
import io.github.amichne.kast.coordinator.CoordinatorStatusDocument
import io.github.amichne.kast.coordinator.CoordinatorStatusProtocol
import io.github.amichne.kast.coordinator.DaemonManagementTarget
import io.github.amichne.kast.coordinator.InstallationLifecycleFence
import io.github.amichne.kast.coordinator.InstallationLifecycleStartAdmission
import io.github.amichne.kast.coordinator.ManagementRuntimeProjection
import io.github.amichne.kast.coordinator.WorkerControlFailure
import io.github.amichne.kast.coordinator.coordinatorConfigurationIdentity
import io.github.amichne.kast.coordinator.protocol.ThreadBindingOwner
import io.github.amichne.kast.coordinator.rejectedCoordinatorControl
import io.github.amichne.kast.distribution.contract.HostedServiceStatus
import io.github.amichne.kast.distribution.contract.InstallationLayout
import io.github.amichne.kast.distribution.contract.InstallationManifest
import io.github.amichne.kast.distribution.contract.additiveInstallationManifestJson
import io.github.amichne.kast.distribution.contract.configuration.ResolvedKastConfiguration
import io.github.amichne.kast.kernel.Refinement
import io.ktor.server.websocket.DefaultWebSocketServerSession
import io.ktor.websocket.Frame
import io.ktor.websocket.readText
import io.ktor.websocket.send
import java.nio.file.Files
import java.nio.file.LinkOption
import java.nio.file.NoSuchFileException
import java.nio.file.Path
import java.util.concurrent.atomic.AtomicBoolean
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.serialization.json.Json

/** Coordinator status only. The Host exclusively owns semantic execution and project lifetime. */
internal class CoordinatorControl
private constructor(
    private val installation: InstallationLayout,
    private val owner: ThreadBindingOwner.Installation,
    private val generation: CoordinatorServiceGeneration,
    private val configuration: ResolvedKastConfiguration,
    private val stoppedMarker: Path,
    private val sessions: DaemonSessions,
    private val preparations: WorkspacePreparations,
    private val hostedServices: () -> List<HostedServiceStatus>,
    val privateEndpoint: Boolean,
    semantic: CoordinatorExecution?,
    private val requestRetirement: (() -> Unit)?,
) {
    private val closed = AtomicBoolean(false)
    // Capture once: replacing installed bytes cannot change this process's loaded version.
    private val loadedVersion = captureLoadedControlVersion(installation)
    private val target =
        DaemonManagementTarget(
            owner.installationId.value,
            owner.stateEpoch.value.toString(),
            generation.value.toString(),
            coordinatorConfigurationIdentity(configuration),
        )
    private val operations = CoordinatorOperations(target, ::available, semantic)
    private val management =
        DaemonManagement(
            target,
            ::available,
            ::status,
            sessions,
            ManagedDaemonWorkspacePreparation(preparations),
            ::managementProjection,
            requestRetirement?.let { ::retire },
        )

    private fun status() =
        CoordinatorStatusDocument(
            CoordinatorServiceState.READY,
            owner.installationId.value,
            owner.stateEpoch.value.toString(),
            generation.value.toString(),
            coordinatorConfigurationIdentity(configuration),
            0,
            0,
            emptyList(),
        )

    private fun managementProjection(): ManagementRuntimeProjection {
        val connections =
            when (val observed = sessions.inspectSessions()) {
                is DaemonSessionInspection.Prepared -> observed.connections.size
                DaemonSessionInspection.Closed,
                DaemonSessionInspection.Pending,
                DaemonSessionInspection.Rejected -> null
            }
        return ManagementRuntimeProjection(loadedVersion, preparations.activeRoots(), connections, hostedServices())
    }

    suspend fun handleManagement(session: DefaultWebSocketServerSession) {
        val frame =
            withTimeoutOrNull(CoordinatorOperationalLimits.managementExchange.value) {
                session.incoming.receiveCatching().getOrNull()
            }
        if (frame !is Frame.Text) return
        val reply = management.respond(frame.readText())
        try {
            session.send(reply.text)
            session.flush()
        } finally {
            if (reply.requestsRetirement) requestRetirement?.invoke()
        }
    }

    /** Only an installation lifecycle transition retires this generation; ordinary workspace stop never does. */
    private fun retire(): DaemonRetirementAdmission {
        if (
            InstallationLifecycleFence.observe(installation.version.path) !=
                InstallationLifecycleStartAdmission.TRANSITION_IN_PROGRESS
        )
            return DaemonRetirementAdmission.UNFENCED
        closed.set(true)
        return DaemonRetirementAdmission.ACCEPTED
    }

    suspend fun drain() {
        closed.set(true)
        try {
            val _ = operations.settle(CoordinatorOperationalLimits.serviceRetirement.value)
        } finally {
            preparations.close()
        }
    }

    suspend fun handleSemantic(session: DefaultWebSocketServerSession) = operations.handle(session)

    val servesInvocations: Boolean
        get() = privateEndpoint && operations.servesInvocations

    suspend fun handleInvocation(session: DefaultWebSocketServerSession) = operations.handleInvocation(session)

    suspend fun handle(session: DefaultWebSocketServerSession) {
        val frame =
            withTimeoutOrNull(CoordinatorOperationalLimits.workerControlHandshake.value) {
                session.incoming.receiveCatching().getOrNull()
            }
        val request =
            try {
                val text = (frame as? Frame.Text)?.readText() ?: return
                if (text.toByteArray().size > CoordinatorStatusProtocol.maximumCommandBytes) return
                Json.decodeFromString<CoordinatorControlRequest>(text)
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                session.send(rejectedCoordinatorControl(WorkerControlFailure.INVALID_REQUEST))
                return
            }
        val response =
            when (request.action) {
                CoordinatorControlAction.STATUS ->
                    if (available())
                        CoordinatorStatusProtocol.encode(
                            owner.installationId.value,
                            owner.stateEpoch.value.toString(),
                            generation.value.toString(),
                            coordinatorConfigurationIdentity(configuration),
                        )
                    else rejectedCoordinatorControl(WorkerControlFailure.LIFECYCLE_TRANSITION)
                CoordinatorControlAction.DEMAND,
                CoordinatorControlAction.RETIRED ->
                    rejectedCoordinatorControl(WorkerControlFailure.ISOLATED_RUNTIME_RETIRED)
            }
        session.send(response)
    }

    private fun available(): Boolean =
        !closed.get() &&
            InstallationLifecycleFence.observe(installation.version.path) ==
                InstallationLifecycleStartAdmission.AVAILABLE &&
            try {
                Files.readAttributes(
                    stoppedMarker,
                    java.nio.file.attribute.BasicFileAttributes::class.java,
                    LinkOption.NOFOLLOW_LINKS,
                )
                false
            } catch (_: NoSuchFileException) {
                true
            } catch (_: Exception) {
                false
            }

    companion object {
        fun create(
            installation: InstallationLayout,
            owner: ThreadBindingOwner.Installation,
            generation: CoordinatorServiceGeneration,
            configuration: ResolvedKastConfiguration,
            stoppedMarker: Path,
            sessions: DaemonSessions,
            preparations: WorkspacePreparations,
            hostedServices: () -> List<HostedServiceStatus> = { emptyList() },
            privateEndpoint: Boolean,
            semantic: CoordinatorExecution? = null,
            requestRetirement: (() -> Unit)? = null,
        ): Refinement<CoordinatorControl, WorkerControlFailure> =
            try {
                val installationRoot = installation.version.path
                val legacy = installation.state.legacyWorkers
                when {
                    installationRoot.toRealPath() != installationRoot ||
                        InstallationLifecycleFence.observe(installationRoot) !=
                            InstallationLifecycleStartAdmission.AVAILABLE ->
                        Refinement.Rejected(WorkerControlFailure.LIFECYCLE_TRANSITION)
                    Files.exists(legacy, LinkOption.NOFOLLOW_LINKS) &&
                        (!Files.isDirectory(legacy, LinkOption.NOFOLLOW_LINKS) ||
                            Files.list(legacy).use { it.findAny().isPresent }) ->
                        Refinement.Rejected(WorkerControlFailure.RECOVERY_REQUIRED)
                    else ->
                        Refinement.Refined(
                            CoordinatorControl(
                                installation,
                                owner,
                                generation,
                                configuration,
                                stoppedMarker,
                                sessions,
                                preparations,
                                hostedServices,
                                privateEndpoint,
                                semantic,
                                requestRetirement,
                            )
                        )
                }
            } catch (_: Exception) {
                Refinement.Rejected(WorkerControlFailure.RECEIPT_REJECTED)
            }
    }
}

internal fun captureLoadedControlVersion(installation: InstallationLayout): String? {
    val manifest = installation.payload.manifest
    return try {
        if (
            Files.isRegularFile(manifest, LinkOption.NOFOLLOW_LINKS) &&
                Files.size(manifest) <= CONTROL_MANIFEST_MAXIMUM_BYTES
        )
            additiveInstallationManifestJson
                .decodeFromString<InstallationManifest>(Files.readString(manifest))
                .semanticVersion
        else null
    } catch (_: Exception) {
        null
    }
}

private const val CONTROL_MANIFEST_MAXIMUM_BYTES = 67_108_864L
