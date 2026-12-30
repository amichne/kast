package io.github.amichne.kast.coordinator

import io.github.amichne.kast.coordinator.ide.HostChildRetention
import io.github.amichne.kast.coordinator.ide.HostIncarnationFailure
import io.github.amichne.kast.coordinator.ide.HostSocketClient
import io.github.amichne.kast.coordinator.ide.HostStage
import io.github.amichne.kast.coordinator.ide.IdeLifecycleClient
import io.github.amichne.kast.coordinator.ide.observeHostStage
import io.github.amichne.kast.coordinator.runtime.ExistingWorkspaceDemand
import io.github.amichne.kast.coordinator.runtime.JsonLineWorkspacePreparationObserver
import io.github.amichne.kast.coordinator.runtime.PreparedWorkspaceDemand
import io.github.amichne.kast.coordinator.runtime.RunningHostDemand
import io.github.amichne.kast.coordinator.runtime.WorkspaceDemand
import io.github.amichne.kast.coordinator.runtime.WorkspacePreparations
import io.github.amichne.kast.distribution.contract.HostedServiceStatus
import io.github.amichne.kast.distribution.contract.configuration.ResolvedKastConfiguration
import io.github.amichne.kast.kernel.Refinement
import io.github.amichne.kast.protocol.contract.IdeProjectTarget
import io.github.amichne.kast.protocol.contract.WorkspaceLifecycleRequest
import java.nio.file.Path
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runInterruptible

/** Preparation and existing-authority access share one admitted Host configuration. */
internal class InstalledWorkspacePreparation(
    home: Path,
    configuration: ResolvedKastConfiguration,
    requester: String,
    private val ioDispatcher: CoroutineDispatcher = Dispatchers.IO,
) {
    val lifecycle = installedWorkspaceLifecycleClient(home, configuration, HostChildRetention.Retained())
    private val native = HostSocketClient(home, configuration)

    fun hostedServices(registryPath: Path): List<HostedServiceStatus> =
        registeredHostedServices(WorkspaceEnrollmentStore(registryPath).snapshot(), registryPath, native::observedHosts)

    val operations =
        WorkspacePreparations(
            CoroutineScope(ioDispatcher),
            { request ->
                runInterruptible(ioDispatcher) {
                    observeHostStage(HostStage.LIFECYCLE_PREPARATION) {
                        lifecycle.execute(request, requester)
                    }
                }
            },
            observer = JsonLineWorkspacePreparationObserver(System.err, configuration.debug),
            budget = configuration.workspacePreparationWait.duration,
        )
    val existing: WorkspaceDemand = ExistingWorkspaceDemand(native, ioDispatcher)
    val demand =
        PreparedWorkspaceDemand(
            operations,
            {
                runInterruptible(ioDispatcher) {
                    observeHostStage(HostStage.LIFECYCLE_INSPECTION) {
                        lifecycle.execute(WorkspaceLifecycleRequest.Inspect, requester)
                    }
                }
            },
            { workspace, attempt -> runInterruptible(ioDispatcher) { native.queryPrepared(workspace, attempt) } },
        )
    val running: WorkspaceDemand = RunningHostDemand(existing, demand)

    suspend fun observeHost(target: IdeProjectTarget) =
        runInterruptible(ioDispatcher) {
            (lifecycle as? IdeLifecycleClient)?.observeHost(target)
                ?: Refinement.Rejected(HostIncarnationFailure.INSPECTION_REJECTED)
        }
}
