package io.github.amichne.kast.cli.installation

import io.github.amichne.kast.coordinator.ide.IdeLifecycleClient
import io.github.amichne.kast.coordinator.ide.IdeLifecycleDeployment
import io.github.amichne.kast.distribution.cli.ContainerProfileRoot
import io.github.amichne.kast.distribution.contract.InstallationLayout
import io.github.amichne.kast.distribution.managed.ManagedHeadlessInstallation
import io.github.amichne.kast.distribution.managed.SelectedIdeLaunch
import io.github.amichne.kast.kernel.ReadLimits
import io.github.amichne.kast.kernel.Refinement
import io.github.amichne.kast.platform.process.ManagedHostControl
import io.github.amichne.kast.protocol.contract.IdeHostRuntimeIdentity
import io.github.amichne.kast.protocol.contract.IdeLifecycleFailure
import io.github.amichne.kast.protocol.contract.IdeLifecycleResult
import java.nio.file.Files
import java.nio.file.LinkOption.NOFOLLOW_LINKS
import java.nio.file.Path
import java.util.UUID
import java.util.concurrent.TimeUnit
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json

@Serializable
internal enum class ManagedHeadlessShutdownFailure {
    ADMISSION_REJECTED,
    HOST_REJECTED,
    PROFILE_LOCK_UNPROVEN,
    HOST_NOT_SETTLED,
    /** An edit of the workspace has no end. The Host accepts requests again, so a restore can end the edit. */
    EDIT_UNFINISHED,
    HOST_DID_NOT_EXIT,
    INTERRUPTED,
}

internal sealed interface ManagedHeadlessShutdownOutcome {
    data object Completed : ManagedHeadlessShutdownOutcome

    /** The Host still worked at the settlement deadline, so its owned process was asked to terminate and exited. */
    data object Terminated : ManagedHeadlessShutdownOutcome

    data class Rejected(val failure: ManagedHeadlessShutdownFailure) : ManagedHeadlessShutdownOutcome
}

/** The root whose recorded Host selection one managed shutdown reads; it reads nothing else beneath that root. */
internal sealed interface ManagedHeadlessRoot {
    val selectedIde: Path

    data class Installation(val layout: InstallationLayout) : ManagedHeadlessRoot {
        override val selectedIde: Path
            get() = layout.configuration.selectedIde
    }

    data class Container(val profile: ContainerProfileRoot) : ManagedHeadlessRoot {
        override val selectedIde: Path
            get() = profile.selectedIde
    }

    companion object {
        /**
         * An absent selector, or the installation's own configuration file, selects the installation that owns this
         * executable. Any other selector names a container profile, because a private workspace runs the installation's
         * executable with its own configuration. A selector too shallow to name a profile selects the installation.
         */
        fun select(installation: InstallationLayout, configurationFile: String?): ManagedHeadlessRoot {
            val file = configurationFile?.let(Path::of) ?: return Installation(installation)
            if (file == installation.configuration.environment) return Installation(installation)
            return ContainerProfileRoot.ofConfigurationFile(file)?.let(::Container) ?: Installation(installation)
        }
    }
}

/** An explicit private deployment uses the Host settlement protocol, never desktop service control. */
internal fun shutdownManagedHeadless(
    root: ManagedHeadlessRoot,
    home: Path,
    state: Path,
): ManagedHeadlessShutdownOutcome {
    val launch =
        try {
            val bytes = Files.newInputStream(root.selectedIde).use { it.readNBytes(4097) }
            if (bytes.size > 4096)
                return ManagedHeadlessShutdownOutcome.Rejected(ManagedHeadlessShutdownFailure.ADMISSION_REJECTED)
            Json.decodeFromString<SelectedIdeLaunch>(bytes.decodeToString()) as? SelectedIdeLaunch.Resolved
                ?: return ManagedHeadlessShutdownOutcome.Rejected(ManagedHeadlessShutdownFailure.ADMISSION_REJECTED)
        } catch (_: Exception) {
            return ManagedHeadlessShutdownOutcome.Rejected(ManagedHeadlessShutdownFailure.ADMISSION_REJECTED)
        }
    val admitted = ManagedHeadlessInstallation.resolve(launch, state, home)
    if (admitted !is Refinement.Refined)
        return ManagedHeadlessShutdownOutcome.Rejected(ManagedHeadlessShutdownFailure.ADMISSION_REJECTED)
    val runtime = admitted.value
    val configuration =
        io.github.amichne.kast.distribution.contract.configuration.ResolvedKastConfiguration.resolve(
            io.github.amichne.kast.distribution.contract.configuration.ConfigurationSources(
                environment = mapOf("KAST_MANAGED_HEADLESS_STATE" to state.toString())
            )
        )
    if (configuration !is Refinement.Refined)
        return ManagedHeadlessShutdownOutcome.Rejected(ManagedHeadlessShutdownFailure.ADMISSION_REJECTED)
    val selection = configuration.value.managedHeadlessState
    val client = shutdownClient(runtime, state, home)
    val owned = mutableMapOf<ManagedIdeProcess, ManagedHostControl>()
    val execute: (ManagedHostRequest) -> ManagedHostResponse = {
        executeManagedHost(it, home, selection, processes = { observeOwnedHeadlessProcess(runtime, client, owned) })
    }
    return stopManagedHeadlessHost(
        runtime.launch.home,
        runtime.config.toString(),
        execute,
        awaitExit = { process ->
            owned[process]?.awaitExit(HOST_EXIT_SECONDS) {
                observeManagedProcessState(process.pid) ==
                    io.github.amichne.kast.distribution.contract.ObservedProcessState.EXITED
            } == true
        },
        terminate = { process -> owned[process]?.terminate() == true },
    )
}

private fun shutdownClient(runtime: ManagedHeadlessInstallation, state: Path, home: Path): IdeLifecycleClient =
    IdeLifecycleClient(
        home,
        state.fileSystem.getPath(runtime.launch.home),
        // Shutdown inspects and stops an existing Host; it never launches one.
        deployment =
            IdeLifecycleDeployment.Headless(
                state,
                io.github.amichne.kast.distribution.contract.configuration.HostIdleShutdown.Disabled,
                io.github.amichne.kast.distribution.contract.configuration.HostHeapPolicy.Inherit,
                ReadLimits.Default,
            ),
    )

/** The private endpoint nominates one process. Unrelated same-user processes are outside its scope. */
private fun observeOwnedHeadlessProcess(
    runtime: ManagedHeadlessInstallation,
    client: IdeLifecycleClient,
    owned: MutableMap<ManagedIdeProcess, ManagedHostControl>,
): ManagedProcessInventory {
    val inspected = client.inspectForInstallation()
    if (inspected is IdeLifecycleResult.Blocked && inspected.reason == IdeLifecycleFailure.HOST_UNAVAILABLE) {
        return unavailableHeadlessInventory(runtime.config)
    }
    val identity =
        (inspected as? IdeLifecycleResult.Inspected)?.runtimeIdentity ?: return ManagedProcessInventory.Unavailable
    val control = ManagedHostControl.observe(runtime, identity.pid, identity.processStartEpochMillis)
    if (control !is Refinement.Refined) return ManagedProcessInventory.Unavailable
    val process = ManagedIdeProcess(identity.pid, identity.processStartEpochMillis, runtime.launch.executable)
    owned[process] = control.value
    return ManagedProcessInventory.Captured(listOf(process))
}

/** A missing endpoint cannot settle a profile whose IDE lock remains. Only the workspace owner has retirement proof. */
internal fun unavailableHeadlessInventory(profile: Path): ManagedProcessInventory =
    if (Files.notExists(profile.resolve(".lock"), NOFOLLOW_LINKS)) ManagedProcessInventory.Captured(emptyList())
    else ManagedProcessInventory.ProfileLockUnproven

/**
 * The adapter proves profile/process identity on every exchange; no signal targets an unadmitted process.
 *
 * Settlement fences the Host's admission, so a Host that still works at the settlement deadline can serve no new
 * request. [terminate] then asks that exact admitted process to exit rather than leaving it fenced and running. A Host
 * that refuses settlement, for example over an unresolved change, is never signalled.
 */
internal fun stopManagedHeadlessHost(
    idea: String,
    profile: String,
    execute: (ManagedHostRequest) -> ManagedHostResponse,
    awaitExit: (ManagedIdeProcess) -> Boolean,
    terminate: (ManagedIdeProcess) -> Boolean,
    pauseSettlement: () -> Unit = { Thread.sleep(SETTLEMENT_POLL_MILLIS) },
    nanoTime: () -> Long = System::nanoTime,
): ManagedHeadlessShutdownOutcome {
    try {
        val inspected = execute(ManagedHostRequest.Inspect(idea, profile))
        if (inspected is ManagedHostResponse.Rejected && inspected.reason == ManagedHostFailure.PROFILE_LOCK_UNPROVEN)
            return ManagedHeadlessShutdownOutcome.Rejected(ManagedHeadlessShutdownFailure.PROFILE_LOCK_UNPROVEN)
        if (inspected !is ManagedHostResponse.Inspected)
            return ManagedHeadlessShutdownOutcome.Rejected(ManagedHeadlessShutdownFailure.HOST_REJECTED)
        if (inspected.processes.isEmpty()) return ManagedHeadlessShutdownOutcome.Completed
        val process =
            inspected.processes.singleOrNull()
                ?: return ManagedHeadlessShutdownOutcome.Rejected(ManagedHeadlessShutdownFailure.HOST_REJECTED)
        val host =
            inspected.result as? IdeLifecycleResult.Inspected
                ?: return ManagedHeadlessShutdownOutcome.Rejected(ManagedHeadlessShutdownFailure.HOST_REJECTED)
        val identity = host.runtimeIdentity
        if (identity == null)
            return ManagedHeadlessShutdownOutcome.Rejected(ManagedHeadlessShutdownFailure.ADMISSION_REJECTED)
        val transaction = managedShutdownTransaction(identity)
        val settled =
            settleManagedHeadlessHost(idea, profile, host.host, transaction, execute, pauseSettlement, nanoTime)
        return stopSettledHost(settled, process, awaitExit, terminate) {
            execute(ManagedHostRequest.Stop(idea, profile, host.host, transaction))
        }
    } catch (_: InterruptedException) {
        Thread.currentThread().interrupt()
        return ManagedHeadlessShutdownOutcome.Rejected(ManagedHeadlessShutdownFailure.INTERRUPTED)
    }
}

private fun stopSettledHost(
    settled: ManagedHostResponse,
    process: ManagedIdeProcess,
    awaitExit: (ManagedIdeProcess) -> Boolean,
    terminate: (ManagedIdeProcess) -> Boolean,
    stop: () -> ManagedHostResponse,
): ManagedHeadlessShutdownOutcome {
    if (settled is ManagedHostResponse.Inspected && settled.result is IdeLifecycleResult.HostSettling) {
        return if (terminate(process) && awaitExit(process)) ManagedHeadlessShutdownOutcome.Terminated
        else ManagedHeadlessShutdownOutcome.Rejected(ManagedHeadlessShutdownFailure.HOST_DID_NOT_EXIT)
    }
    if (settled !is ManagedHostResponse.Inspected || settled.result !is IdeLifecycleResult.HostSettled)
        return ManagedHeadlessShutdownOutcome.Rejected(settlementFailure(settled))
    val stopped = stop()
    if (stopped !is ManagedHostResponse.Inspected || stopped.result !is IdeLifecycleResult.HostStopRequested)
        return ManagedHeadlessShutdownOutcome.Rejected(ManagedHeadlessShutdownFailure.HOST_REJECTED)
    return if (awaitExit(process)) ManagedHeadlessShutdownOutcome.Completed
    else ManagedHeadlessShutdownOutcome.Rejected(ManagedHeadlessShutdownFailure.HOST_DID_NOT_EXIT)
}

private fun settlementFailure(settled: ManagedHostResponse): ManagedHeadlessShutdownFailure {
    val result =
        when (settled) {
            is ManagedHostResponse.Inspected -> settled.result
            is ManagedHostResponse.Rejected -> settled.result
        }
    return if (result is IdeLifecycleResult.Blocked && result.reason == IdeLifecycleFailure.MUTATION_RECOVERY_REQUIRED)
        ManagedHeadlessShutdownFailure.EDIT_UNFINISHED
    else ManagedHeadlessShutdownFailure.HOST_NOT_SETTLED
}

// A settled Host still saves its project and closes its indexes. A slow machine needed 12.2 seconds.
private const val HOST_EXIT_SECONDS = 60L
private const val SETTLEMENT_POLL_MILLIS = 50L
private const val SETTLEMENT_DEADLINE_SECONDS = 20L

private fun settleManagedHeadlessHost(
    idea: String,
    profile: String,
    host: String,
    transaction: String,
    execute: (ManagedHostRequest) -> ManagedHostResponse,
    pauseSettlement: () -> Unit,
    nanoTime: () -> Long,
): ManagedHostResponse {
    var settled = execute(ManagedHostRequest.Settle(idea, profile, host, transaction))
    val settlementDeadline = nanoTime() + TimeUnit.SECONDS.toNanos(SETTLEMENT_DEADLINE_SECONDS)
    while (
        settled is ManagedHostResponse.Inspected &&
            settled.result is IdeLifecycleResult.HostSettling &&
            nanoTime() < settlementDeadline
    ) {
        pauseSettlement()
        settled = execute(ManagedHostRequest.Settle(idea, profile, host, transaction))
    }
    return settled
}

/** Retries in separate Control processes reclaim only this exact Host's shutdown fence. */
internal fun managedShutdownTransaction(identity: IdeHostRuntimeIdentity): String {
    val owner =
        ManagedShutdownOwner(
            identity.ideaHome,
            identity.profile,
            identity.pid,
            identity.processStartEpochMillis,
            identity.hostLifetime,
        )
    return "shutdown-v1:" + UUID.nameUUIDFromBytes(Json.encodeToString(owner).encodeToByteArray())
}

/** Keep this versioned key stable across Control upgrades while the same Host is running. */
@Serializable
private data class ManagedShutdownOwner(
    val ideaHome: String,
    val profile: String,
    val pid: Long,
    val processStartEpochMillis: Long,
    val hostLifetime: String,
)
