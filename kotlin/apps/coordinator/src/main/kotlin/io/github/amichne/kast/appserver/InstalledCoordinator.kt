package io.github.amichne.kast.appserver

import io.github.amichne.kast.appserver.protocol.ThreadBindingOwner
import io.github.amichne.kast.appserver.provider.BrokerExecutable
import io.github.amichne.kast.appserver.runtime.*
import io.github.amichne.kast.distribution.contract.InstallationLayout
import io.github.amichne.kast.distribution.contract.configuration.ConfigurationOwner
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
        activitySink: BrokerStartupActivitySink = JsonLineBrokerStartupActivitySink(System.err),
    ): Refinement<InstalledCoordinatorOptions, InstalledBrokerServerConfigurationFailure> {
        fun reject(failure: InstalledBrokerServerConfigurationFailure) = Refinement.Rejected(failure)
        val executable =
            when (val admission = BrokerExecutable.admit(kast)) {
                is Refinement.Refined -> admission.value.path
                is Refinement.Rejected ->
                    return reject(InstalledBrokerServerConfigurationFailure.KAST_EXECUTABLE_REJECTED)
            }
        val installation = InstallationLayout.ofKastExecutable(executable)
        val fence = InstallationLifecycleFence.observe(installation.version.path)
        if (fence != InstallationLifecycleStartAdmission.AVAILABLE)
            return reject(InstalledBrokerServerConfigurationFailure.STATE_DIRECTORY_REJECTED)
        val admittedConfiguration =
            when (val admission = InstalledBrokerConfigurationIngress.admit(environment)) {
                is Refinement.Refined -> admission.value
                is Refinement.Rejected ->
                    return reject(InstalledBrokerServerConfigurationFailure.PROVIDER_CONFIGURATION_REJECTED)
            }
        val configuration = admittedConfiguration.configuration
        return try {
            if (user.toRealPath() != user || !Files.isDirectory(user, LinkOption.NOFOLLOW_LINKS))
                return reject(InstalledBrokerServerConfigurationFailure.USER_HOME_REJECTED)
            val rawCodexHome = configuration.ownerInputs(ConfigurationOwner.APP_SERVER)["CODEX_HOME"]
            val codexHome = rawCodexHome?.let { Path.of(it) } ?: user.resolve(".codex")
            if (!codexHome.isAbsolute || codexHome.normalize() != codexHome)
                return reject(InstalledBrokerServerConfigurationFailure.CODEX_HOME_REJECTED)
            val layout = BrokerInstallationLayout.from(executable, codexHome)
            for (directory in listOf(layout.broker, layout.run)) {
                Files.createDirectories(directory)
                if (directory.toRealPath() != directory || !Files.isDirectory(directory, LinkOption.NOFOLLOW_LINKS))
                    return reject(InstalledBrokerServerConfigurationFailure.STATE_DIRECTORY_REJECTED)
                Files.setPosixFilePermissions(directory, PosixFilePermissions.fromString("rwx------"))
            }
            val readiness =
                when (val admission = BrokerServiceReadiness.admit(layout.readiness, environment)) {
                    is BrokerServiceReadinessAdmission.Admitted -> admission.readiness
                    BrokerServiceReadinessAdmission.Rejected ->
                        return reject(InstalledBrokerServerConfigurationFailure.READINESS_REJECTED)
                }
            val socket =
                when (val admission = BrokerSocketPath.prepareInstalled(layout.run.resolve("c.sock"))) {
                    is Validation.Validated -> admission.value
                    is Validation.Rejected ->
                        return reject(InstalledBrokerServerConfigurationFailure.SOCKET_PATH_REJECTED)
                }
            Refinement.Refined(
                InstalledCoordinatorOptions(
                    executable,
                    user,
                    environment.toMap(),
                    installation,
                    socket,
                    layout.broker,
                    readiness,
                    configuration,
                    activitySink,
                )
            )
        } catch (_: Exception) {
            reject(InstalledBrokerServerConfigurationFailure.STATE_DIRECTORY_REJECTED)
        }
    }
}

internal sealed interface InstalledCoordinatorStart {
    data class Started(val coordinator: InstalledCoordinator) : InstalledCoordinatorStart

    data class Rejected(val failure: BrokerServerFailure) : InstalledCoordinatorStart
}

internal class InstalledCoordinator
private constructor(
    private val server: KtorBrokerServer,
    private val readiness: OwnedBrokerServiceReadiness?,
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
                        return InstalledCoordinatorStart.Rejected(BrokerServerFailure.PROTOCOL_CONFIGURATION_REJECTED)
                }
            val activity = BrokerStartupActivityPublisher(options.activitySink)
            var stage = BrokerStartupStage.READINESS_ACQUISITION
            activity.started(stage)
            val readiness =
                when (val admission = options.readiness.begin()) {
                    BrokerReadinessBeginning.NotManaged -> null
                    is BrokerReadinessBeginning.Begun -> admission.owned
                    BrokerReadinessBeginning.Rejected -> {
                        activity.rejected(
                            stage,
                            BrokerStartupRejection.Coordinator(BrokerServerFailure.READINESS_REJECTED),
                        )
                        return InstalledCoordinatorStart.Rejected(BrokerServerFailure.READINESS_REJECTED)
                    }
                }
            activity.completed(stage)
            fun reject(failure: BrokerServerFailure): InstalledCoordinatorStart.Rejected {
                activity.rejected(stage, BrokerStartupRejection.Coordinator(failure))
                readiness?.reject(failure)
                return InstalledCoordinatorStart.Rejected(failure)
            }
            stage = BrokerStartupStage.INSTALLATION_OWNERSHIP
            activity.started(stage)
            val generation =
                when (val management = options.readiness) {
                    is BrokerServiceReadiness.Managed -> management.instanceId
                    BrokerServiceReadiness.Standalone -> BrokerServiceGeneration.fresh()
                }
            val installation = options.installation.version.path
            val owner =
                when (val ownership = BrokerInstallationState.admitSemantic(installation, generation)) {
                    is Refinement.Refined -> ownership.value
                    is Refinement.Rejected -> return reject(ownership.failure.serverFailure())
                }
            activity.completed(stage)
            val preparation =
                InstalledWorkspacePreparation(options.userHome, options.configuration, owner.installationId.value)
            val registryPath = options.installation.configuration.workspaceRegistry
            val retirement = CompletableDeferred<Unit>()
            stage = BrokerStartupStage.WORKER_CONTROL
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
                        return reject(BrokerServerFailure.STATE_DIRECTORY_REJECTED)
                    }
                }
            activity.completed(stage)
            stage = BrokerStartupStage.PUBLIC_SERVER
            activity.started(stage)
            val server =
                when (val started = KtorBrokerServer.startCoordinator(options.socket, control)) {
                    is KtorBrokerServerStart.Started -> started.server
                    is KtorBrokerServerStart.Rejected -> {
                        control.drain()
                        return reject(BrokerServerFailure.SERVER_REJECTED)
                    }
                }
            activity.completed(stage)
            return completeStartup(server, readiness, activity, owner, retirement)
        }

        private suspend fun completeStartup(
            server: KtorBrokerServer,
            readiness: OwnedBrokerServiceReadiness?,
            activity: BrokerStartupActivityPublisher,
            owner: ThreadBindingOwner.Installation,
            retirement: CompletableDeferred<Unit>,
        ): InstalledCoordinatorStart {
            val peer =
                if (readiness != null) {
                    server.semanticPeer(owner.installationId.value)
                        ?: run {
                            server.close()
                            readiness.reject(BrokerServerFailure.READINESS_REJECTED)
                            return InstalledCoordinatorStart.Rejected(BrokerServerFailure.READINESS_REJECTED)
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
