package io.github.amichne.kast.cli.direct

import io.github.amichne.kast.cli.installation.observeManagedProcessState
import io.github.amichne.kast.coordinator.ide.IdeLifecycleClient
import io.github.amichne.kast.coordinator.ide.IdeLifecycleDeployment
import io.github.amichne.kast.distribution.cli.WorkspaceSeedEndpoint
import io.github.amichne.kast.distribution.cli.WorkspaceSeedHostProbe
import io.github.amichne.kast.distribution.cli.WorkspaceSeedStop
import io.github.amichne.kast.distribution.cli.WorkspaceSeedTarget
import io.github.amichne.kast.distribution.contract.ObservedProcessState
import io.github.amichne.kast.distribution.contract.configuration.HostHeapPolicy
import io.github.amichne.kast.distribution.contract.configuration.HostIdleShutdown
import io.github.amichne.kast.distribution.managed.ManagedHeadlessInstallation
import io.github.amichne.kast.distribution.managed.SelectedIdeInstallation
import io.github.amichne.kast.distribution.managed.SelectedIdeLaunch
import io.github.amichne.kast.kernel.ReadLimits
import io.github.amichne.kast.kernel.Refinement
import io.github.amichne.kast.platform.process.ManagedHostControl
import io.github.amichne.kast.protocol.contract.IdeHostRuntimeIdentity
import io.github.amichne.kast.protocol.contract.IdeHostStopRequirement
import io.github.amichne.kast.protocol.contract.IdeLifecycleCommand
import io.github.amichne.kast.protocol.contract.IdeLifecycleFailure
import io.github.amichne.kast.protocol.contract.IdeLifecycleResult
import java.nio.file.Path
import java.util.UUID

/** Only preparation uses this transport. Neither operation launches a Host or sends a process signal. */
internal object WorkspaceSeedHost : WorkspaceSeedHostProbe {
    override fun inspect(runtime: Path, state: Path, home: Path): WorkspaceSeedEndpoint {
        val inspected = client(runtime, state, home).inspectForInstallation()
        return if (inspected is IdeLifecycleResult.Blocked && inspected.reason == IdeLifecycleFailure.HOST_UNAVAILABLE)
            WorkspaceSeedEndpoint.HOST_UNAVAILABLE
        else WorkspaceSeedEndpoint.UNPROVEN
    }

    override fun stopIfIdle(target: WorkspaceSeedTarget): WorkspaceSeedStop {
        val launch = SelectedIdeInstallation.resolve(target.runtime)
        if (launch !is SelectedIdeLaunch.Resolved) return WorkspaceSeedStop.DECLINED
        val runtime = ManagedHeadlessInstallation.resolve(launch, target.state, target.home)
        if (runtime !is Refinement.Refined) return WorkspaceSeedStop.DECLINED
        val client = client(target.runtime, target.state, target.home)
        val live = client.inspectForInstallation() as? IdeLifecycleResult.Inspected ?: return WorkspaceSeedStop.DECLINED
        val identity = live.matchingHost(target, runtime.value) ?: return WorkspaceSeedStop.DECLINED
        val control = ManagedHostControl.observe(runtime.value, identity.pid, identity.processStartEpochMillis)
        if (control !is Refinement.Refined) return WorkspaceSeedStop.DECLINED
        return requestIdleSeedStop(identity, client::manageInstallation) {
            control.value.awaitExit(HOST_EXIT_SECONDS) {
                observeManagedProcessState(identity.pid) == ObservedProcessState.EXITED
            }
        }
    }

    private fun IdeLifecycleResult.Inspected.matchingHost(
        target: WorkspaceSeedTarget,
        runtime: ManagedHeadlessInstallation,
    ): IdeHostRuntimeIdentity? {
        val identity = runtimeIdentity ?: return null
        if (host != target.hostLifetime || identity.hostLifetime != host || identity.pid != target.pid) return null
        if (identity.profile != runtime.config.toString() || identity.ideaHome != runtime.launch.home) return null
        val project = projects.singleOrNull()?.target ?: return null
        return identity.takeIf { project.host == host && project.root == target.workspace.toString() }
    }

    private fun client(runtime: Path, state: Path, home: Path) =
        IdeLifecycleClient(
            home,
            runtime,
            deployment =
                IdeLifecycleDeployment.Headless(
                    state,
                    HostIdleShutdown.Disabled,
                    HostHeapPolicy.Inherit,
                    ReadLimits.Default,
                ),
        )

    private const val HOST_EXIT_SECONDS = 60L
}

/** An ordinary shutdown may terminate a process after its settlement deadline. A seed can only accept a clean exit. */
internal fun requestIdleSeedStop(
    identity: IdeHostRuntimeIdentity,
    exchange: (IdeLifecycleCommand.StopHost) -> IdeLifecycleResult,
    awaitExit: () -> Boolean,
): WorkspaceSeedStop {
    val command =
        IdeLifecycleCommand.StopHost(identity.hostLifetime, UUID.randomUUID().toString(), IdeHostStopRequirement.IDLE)
    val reply = exchange(command)
    if (reply is IdeLifecycleResult.Blocked)
        return when (reply.reason) {
            IdeLifecycleFailure.PROJECT_BUSY,
            IdeLifecycleFailure.MUTATION_RECOVERY_REQUIRED,
            IdeLifecycleFailure.COMPATIBILITY_REJECTED -> WorkspaceSeedStop.DECLINED
            else -> WorkspaceSeedStop.UNCONFIRMED
        }
    if (reply !is IdeLifecycleResult.HostStopRequested) return WorkspaceSeedStop.UNCONFIRMED
    if (reply.host != command.host || reply.transaction != command.transaction || reply.runtimeIdentity != identity)
        return WorkspaceSeedStop.UNCONFIRMED
    return if (awaitExit()) WorkspaceSeedStop.EXITED else WorkspaceSeedStop.UNCONFIRMED
}
