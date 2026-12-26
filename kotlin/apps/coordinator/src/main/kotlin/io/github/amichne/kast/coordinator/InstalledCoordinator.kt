package io.github.amichne.kast.coordinator

import io.github.amichne.kast.coordinator.protocol.ThreadBindingOwner
import io.github.amichne.kast.coordinator.provider.CoordinatorExecutable
import io.github.amichne.kast.coordinator.runtime.*
import io.github.amichne.kast.distribution.contract.InstallationLayout
import io.github.amichne.kast.kernel.Refinement
import io.github.amichne.kast.kernel.Validation
import java.nio.file.Files
import java.nio.file.LinkOption
import java.nio.file.Path
import java.nio.file.attribute.PosixFilePermissions
import java.util.concurrent.atomic.AtomicBoolean
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.selects.select

internal object InstalledCoordinatorConfiguration {
    fun admit(
        kast: Path,
        user: Path,
        environment: Map<String, String>,
        activitySink: CoordinatorStartupActivitySink = JsonLineCoordinatorStartupActivitySink(System.err),
    ): Refinement<InstalledCoordinatorOptions, InstalledCoordinatorServerConfigurationFailure> {
        fun reject(failure: InstalledCoordinatorServerConfigurationFailure) = Refinement.Rejected(failure)
        val executable =
            when (val admission = CoordinatorExecutable.admit(kast)) {
                is Refinement.Refined -> admission.value.path
                is Refinement.Rejected ->
                    return reject(InstalledCoordinatorServerConfigurationFailure.KAST_EXECUTABLE_REJECTED)
            }
        val installation = InstallationLayout.ofKastExecutable(executable)
        val fence = InstallationLifecycleFence.observe(installation.version.path)
        if (fence != InstallationLifecycleStartAdmission.AVAILABLE)
            return reject(InstalledCoordinatorServerConfigurationFailure.STATE_DIRECTORY_REJECTED)
        val configuration =
            when (val admission = InstalledCoordinatorConfigurationIngress.admit(environment)) {
                is Refinement.Refined -> admission.value
                is Refinement.Rejected ->
                    return reject(InstalledCoordinatorServerConfigurationFailure.PROVIDER_CONFIGURATION_REJECTED)
            }
        return try {
            if (user.toRealPath() != user || !Files.isDirectory(user, LinkOption.NOFOLLOW_LINKS))
                return reject(InstalledCoordinatorServerConfigurationFailure.USER_HOME_REJECTED)
            val layout = CoordinatorInstallationLayout.from(executable)
            for (directory in listOf(layout.coordinator, layout.run)) {
                Files.createDirectories(directory)
                if (directory.toRealPath() != directory || !Files.isDirectory(directory, LinkOption.NOFOLLOW_LINKS))
                    return reject(InstalledCoordinatorServerConfigurationFailure.STATE_DIRECTORY_REJECTED)
                Files.setPosixFilePermissions(directory, PosixFilePermissions.fromString("rwx------"))
            }
            val readiness =
                when (val admission = CoordinatorServiceReadiness.admit(layout.readiness, environment)) {
                    is CoordinatorServiceReadinessAdmission.Admitted -> admission.readiness
                    CoordinatorServiceReadinessAdmission.Rejected ->
                        return reject(InstalledCoordinatorServerConfigurationFailure.READINESS_REJECTED)
                }
            val socket =
                when (val admission = CoordinatorSocketPath.prepareInstalled(layout.run.resolve("c.sock"))) {
                    is Validation.Validated -> admission.value
                    is Validation.Rejected ->
                        return reject(InstalledCoordinatorServerConfigurationFailure.SOCKET_PATH_REJECTED)
                }
            Refinement.Refined(
                InstalledCoordinatorOptions(
                    executable,
                    user,
                    environment.toMap(),
                    installation,
                    socket,
                    layout.coordinator,
                    readiness,
                    configuration,
                    activitySink,
                )
            )
        } catch (_: Exception) {
            reject(InstalledCoordinatorServerConfigurationFailure.STATE_DIRECTORY_REJECTED)
        }
    }
}

internal sealed interface InstalledCoordinatorStart {
    data class Started(val coordinator: InstalledCoordinator) : InstalledCoordinatorStart

    data class Rejected(val failure: CoordinatorServerFailure) : InstalledCoordinatorStart
}

internal class InstalledCoordinator
private constructor(
    private val server: KtorCoordinatorServer,
    private val readiness: OwnedCoordinatorServiceReadiness?,
    private val retirement: CompletableDeferred<Unit>,
) {
    private val closed = AtomicBoolean(false)
    private val stopped = CompletableDeferred<Unit>()

    /** Completes after close, or once an accepted lifecycle retirement asks the owner to close. */
    suspend fun awaitTermination() = select {
        stopped.onAwait {}
        retirement.onAwait {}
    }

    suspend fun close() {
        if (!closed.compareAndSet(false, true)) {
            stopped.await()
            return
        }
        try {
            server.close()
        } finally {
            readiness?.retire()
            stopped.complete(Unit)
        }
    }

    companion object {
        suspend fun start(
            options: InstalledCoordinatorOptions,
            semantic: CoordinatorOperationExecutor,
        ): InstalledCoordinatorStart = start(options, CoordinatorSemantic.LaunchBound(semantic))

        suspend fun start(
            options: InstalledCoordinatorOptions,
            requests: CoordinatorRequestExecutor,
            invocations: PublicInvocations? = null,
        ): InstalledCoordinatorStart = start(options, CoordinatorSemantic.RequestBound(requests, invocations))

        @Suppress("LongMethod")
        internal suspend fun start(
            options: InstalledCoordinatorOptions,
            selected: CoordinatorSemantic,
        ): InstalledCoordinatorStart {
            // The launch-bound executor resolves only this environment, so its stated tier is the conflict authority.
            val semantic =
                when (val execution = selected.execution(options.environment)) {
                    is Refinement.Refined -> execution.value
                    is Refinement.Rejected ->
                        return InstalledCoordinatorStart.Rejected(
                            CoordinatorServerFailure.PROTOCOL_CONFIGURATION_REJECTED
                        )
                }
            val activity = CoordinatorStartupActivityPublisher(options.activitySink)
            var stage = CoordinatorStartupStage.READINESS_ACQUISITION
            activity.started(stage)
            val readiness =
                when (val admission = options.readiness.begin()) {
                    CoordinatorReadinessBeginning.NotManaged -> null
                    is CoordinatorReadinessBeginning.Begun -> admission.owned
                    CoordinatorReadinessBeginning.Rejected -> {
                        activity.rejected(
                            stage,
                            CoordinatorStartupRejection.Coordinator(CoordinatorServerFailure.READINESS_REJECTED),
                        )
                        return InstalledCoordinatorStart.Rejected(CoordinatorServerFailure.READINESS_REJECTED)
                    }
                }
            activity.completed(stage)
            fun reject(failure: CoordinatorServerFailure): InstalledCoordinatorStart.Rejected {
                activity.rejected(stage, CoordinatorStartupRejection.Coordinator(failure))
                val _ = readiness?.reject(failure)
                return InstalledCoordinatorStart.Rejected(failure)
            }
            stage = CoordinatorStartupStage.INSTALLATION_OWNERSHIP
            activity.started(stage)
            val generation =
                when (val management = options.readiness) {
                    is CoordinatorServiceReadiness.Managed -> management.instanceId
                    CoordinatorServiceReadiness.Standalone -> CoordinatorServiceGeneration.fresh()
                }
            val installation = options.installation.version.path
            val owner =
                when (val ownership = CoordinatorInstallationState.admitSemantic(installation, generation)) {
                    is Refinement.Refined -> ownership.value
                    is Refinement.Rejected -> return reject(ownership.failure.serverFailure())
                }
            activity.completed(stage)
            val preparation =
                InstalledWorkspacePreparation(options.userHome, options.configuration, owner.installationId.value)
            val registryPath = options.installation.configuration.workspaceRegistry
            val retirement = CompletableDeferred<Unit>()
            stage = CoordinatorStartupStage.WORKER_CONTROL
            activity.started(stage)
            val control =
                when (
                    val admission =
                        CoordinatorControl.create(
                            options.installation,
                            owner,
                            generation,
                            options.configuration,
                            stoppedMarker = options.serviceDirectory.resolve("stopped"),
                            sessions = CoordinatorSessions(),
                            preparations = preparation.operations,
                            hostedServices = { preparation.hostedServices(registryPath) },
                            privateEndpoint = true,
                            semantic = semantic,
                            requestRetirement = { retirement.complete(Unit) },
                        )
                ) {
                    is Refinement.Refined -> admission.value
                    is Refinement.Rejected -> {
                        preparation.operations.close()
                        return reject(CoordinatorServerFailure.STATE_DIRECTORY_REJECTED)
                    }
                }
            activity.completed(stage)
            stage = CoordinatorStartupStage.PUBLIC_SERVER
            activity.started(stage)
            val server =
                when (val started = KtorCoordinatorServer.startCoordinator(options.socket, control)) {
                    is KtorCoordinatorServerStart.Started -> started.server
                    is KtorCoordinatorServerStart.Rejected -> {
                        control.drain()
                        return reject(CoordinatorServerFailure.SERVER_REJECTED)
                    }
                }
            activity.completed(stage)
            return completeStartup(server, readiness, activity, owner, retirement)
        }

        private suspend fun completeStartup(
            server: KtorCoordinatorServer,
            readiness: OwnedCoordinatorServiceReadiness?,
            activity: CoordinatorStartupActivityPublisher,
            owner: ThreadBindingOwner.Installation,
            retirement: CompletableDeferred<Unit>,
        ): InstalledCoordinatorStart {
            val peer =
                if (readiness != null) {
                    server.semanticPeer(owner.installationId.value)
                        ?: run {
                            server.close()
                            val _ = readiness.reject(CoordinatorServerFailure.READINESS_REJECTED)
                            return InstalledCoordinatorStart.Rejected(CoordinatorServerFailure.READINESS_REJECTED)
                        }
                } else null
            return when (val outcome = CoordinatorReadinessPublisher.publish(readiness, activity, peer)) {
                CoordinatorReadinessPublication.Ready ->
                    InstalledCoordinatorStart.Started(InstalledCoordinator(server, readiness, retirement))
                is CoordinatorReadinessPublication.Rejected -> {
                    server.close()
                    InstalledCoordinatorStart.Rejected(outcome.failure)
                }
            }
        }
    }
}
