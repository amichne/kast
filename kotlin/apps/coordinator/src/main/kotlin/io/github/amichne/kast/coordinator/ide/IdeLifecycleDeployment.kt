package io.github.amichne.kast.coordinator.ide

import io.github.amichne.kast.distribution.contract.configuration.HostHeapPolicy
import io.github.amichne.kast.distribution.contract.configuration.HostIdleShutdown
import io.github.amichne.kast.distribution.contract.gradle.GradleImportEnvironment
import io.github.amichne.kast.distribution.managed.ManagedHeadlessInstallation
import io.github.amichne.kast.distribution.managed.ManagedHeadlessLaunch
import io.github.amichne.kast.distribution.managed.ManagedHeadlessLaunchFailure
import io.github.amichne.kast.distribution.managed.SelectedIdeInstallation
import io.github.amichne.kast.distribution.managed.SelectedIdeLaunch
import io.github.amichne.kast.kernel.ReadLimits
import io.github.amichne.kast.kernel.Refinement
import io.github.amichne.kast.protocol.contract.IdeHostCompatibilityAdmission
import io.github.amichne.kast.protocol.contract.IdeLifecycleCapabilityName
import io.github.amichne.kast.protocol.contract.IdeLifecycleCommand
import io.github.amichne.kast.protocol.contract.IdeLifecycleFailure
import io.github.amichne.kast.protocol.contract.IdeLifecycleResult
import io.github.amichne.kast.protocol.contract.launchPlatformLine
import java.nio.file.Path

sealed interface IdeLifecycleDeployment {
    /**
     * [idleShutdown], [maxHeap] and [readLimits] apply only when this client launches the Host; a running Host keeps
     * the policy it started with.
     */
    data class Headless(
        val state: Path,
        val idleShutdown: HostIdleShutdown,
        val maxHeap: HostHeapPolicy,
        val readLimits: ReadLimits,
        val gradleEnvironment: GradleImportEnvironment = GradleImportEnvironment.Empty,
    ) : IdeLifecycleDeployment
}

internal sealed interface SelectedLifecycleDeployment {
    data class Headless(
        val installation: ManagedHeadlessInstallation,
        val idleShutdown: HostIdleShutdown,
        val maxHeap: HostHeapPolicy,
        val readLimits: ReadLimits,
        val gradleEnvironment: GradleImportEnvironment,
    ) : SelectedLifecycleDeployment
}

internal fun selectLifecycleDeployment(
    deployment: IdeLifecycleDeployment,
    userHome: Path,
    selectedHome: Path,
): Refinement<SelectedLifecycleDeployment, IdeLifecycleFailure> =
    when (deployment) {
        is IdeLifecycleDeployment.Headless ->
            selectManagedLifecycleDeployment(
                deployment.state,
                deployment.idleShutdown,
                deployment.maxHeap,
                deployment.readLimits,
                deployment.gradleEnvironment,
                userHome,
                selectedHome,
            )
    }

private fun selectManagedLifecycleDeployment(
    state: Path,
    idleShutdown: HostIdleShutdown,
    maxHeap: HostHeapPolicy,
    readLimits: ReadLimits,
    gradleEnvironment: GradleImportEnvironment,
    home: Path,
    idea: Path,
): Refinement<SelectedLifecycleDeployment, IdeLifecycleFailure> {
    if (home != state.resolve("home")) return Refinement.Rejected(IdeLifecycleFailure.UNSUPPORTED_HOST_MODE)
    val launch =
        when (val selected = SelectedIdeInstallation.resolve(idea)) {
            is SelectedIdeLaunch.Unavailable -> return Refinement.Rejected(IdeLifecycleFailure.SELECTED_IDE_UNAVAILABLE)
            is SelectedIdeLaunch.Resolved -> selected
        }
    return when (val admitted = ManagedHeadlessInstallation.resolve(launch, state, home)) {
        is Refinement.Rejected -> Refinement.Rejected(IdeLifecycleFailure.UNSUPPORTED_HOST_MODE)
        is Refinement.Refined ->
            Refinement.Refined(
                SelectedLifecycleDeployment.Headless(
                    admitted.value,
                    idleShutdown,
                    maxHeap,
                    readLimits,
                    gradleEnvironment,
                )
            )
    }
}

internal fun admitLifecycleHost(
    deployment: SelectedLifecycleDeployment,
    host: IdeLifecycleResult.Inspected,
): Refinement<Unit, IdeLifecycleFailure> {
    val identity = host.runtimeIdentity
    val matches =
        when (deployment) {
            is SelectedLifecycleDeployment.Headless ->
                identity != null &&
                    managedIdentityMatches(deployment.installation, identity) &&
                    identity.hostLifetime == host.host
        }
    return if (matches) Refinement.Refined(Unit) else Refinement.Rejected(IdeLifecycleFailure.HOST_IDENTITY_MISMATCH)
}

internal fun launchManagedHeadless(
    deployment: SelectedLifecycleDeployment.Headless,
    platform: IdeLaunchPlatform,
): Refinement<IdeLaunchLifetime, IdeLifecycleFailure> {
    val path =
        when (val selected = platform.executablePath()) {
            is Refinement.Rejected -> return selected
            is Refinement.Refined -> selected.value
        }
    return when (
        val specification =
            ManagedHeadlessLaunch.prepare(
                deployment.installation,
                path,
                deployment.idleShutdown,
                deployment.maxHeap,
                deployment.readLimits,
                deployment.gradleEnvironment,
            )
    ) {
        is Refinement.Rejected ->
            Refinement.Rejected(
                when (specification.failure) {
                    ManagedHeadlessLaunchFailure.METADATA_UNAVAILABLE -> IdeLifecycleFailure.LAUNCH_METADATA_UNAVAILABLE
                    ManagedHeadlessLaunchFailure.INVALID_METADATA -> IdeLifecycleFailure.LAUNCH_METADATA_INVALID
                    ManagedHeadlessLaunchFailure.INVALID_EXECUTABLE_PATH -> IdeLifecycleFailure.LAUNCH_METADATA_INVALID
                    ManagedHeadlessLaunchFailure.WRITE_FAILED -> IdeLifecycleFailure.LAUNCH_FAILED
                }
            )
        is Refinement.Refined ->
            when (val started = platform.startManaged(specification.value)) {
                is Refinement.Rejected -> started
                is Refinement.Refined -> Refinement.Refined(IdeLaunchLifetime.Application(started.value))
            }
    }
}

internal fun admitWorkspaceLifecycleHost(
    home: Path,
    host: IdeLifecycleResult.Inspected,
    command: IdeLifecycleCommand,
    deployment: SelectedLifecycleDeployment,
): Refinement<Unit, IdeLifecycleFailure> {
    when (val admission = admitLifecycleHost(deployment, host)) {
        is Refinement.Rejected -> return admission
        is Refinement.Refined -> Unit
    }
    if (host.home != home.toString()) return Refinement.Rejected(IdeLifecycleFailure.HOST_IDENTITY_MISMATCH)
    if (host.protocol != 1) return Refinement.Rejected(IdeLifecycleFailure.UNSUPPORTED_PROTOCOL)
    if (!host.capabilities.containsAll(WORKSPACE_CAPABILITIES))
        return Refinement.Rejected(IdeLifecycleFailure.CAPABILITY_MISMATCH)
    if (command is IdeLifecycleCommand.Present && IdeLifecycleCapabilityName.PRESENT !in host.capabilities)
        return Refinement.Rejected(IdeLifecycleFailure.CAPABILITY_MISMATCH)
    if (launchPlatformLine(host.build.substringAfter('-').substringBefore('.')) is Refinement.Rejected)
        return Refinement.Rejected(IdeLifecycleFailure.UNSUPPORTED_PLATFORM_LINE)
    return admitHostedCompatibility(host)
}

internal fun admitHostedCompatibility(host: IdeLifecycleResult.Inspected): Refinement<Unit, IdeLifecycleFailure> {
    val required =
        when (val policy = requiredHostedCompatibilityPolicy()) {
            is Refinement.Rejected -> return Refinement.Rejected(IdeLifecycleFailure.COMPATIBILITY_REJECTED)
            is Refinement.Refined -> policy.value
        }
    return if (required.admit(host.compatibility) is IdeHostCompatibilityAdmission.Rejected)
        Refinement.Rejected(IdeLifecycleFailure.COMPATIBILITY_REJECTED)
    else Refinement.Refined(Unit)
}

private val WORKSPACE_CAPABILITIES =
    setOf(
        IdeLifecycleCapabilityName.INSPECT,
        IdeLifecycleCapabilityName.OPEN,
        IdeLifecycleCapabilityName.SYNC,
        IdeLifecycleCapabilityName.CONFIGURE_SYNC,
        IdeLifecycleCapabilityName.RELEASE,
        IdeLifecycleCapabilityName.CLOSE,
        IdeLifecycleCapabilityName.STATUS,
        IdeLifecycleCapabilityName.EXACT_USER_CLOSE,
    )

internal fun managedIdentityMatches(
    installation: ManagedHeadlessInstallation,
    identity: io.github.amichne.kast.protocol.contract.IdeHostRuntimeIdentity,
): Boolean =
    identity.ideaHome == installation.launch.home &&
        identity.profile == installation.config.toString() &&
        identity.pid > 0 &&
        identity.processStartEpochMillis > 0

internal fun GradleImportEnvironment.matches(observed: String?): Boolean =
    observed == identity.value || (observed == null && identity == GradleImportEnvironment.Empty.identity)
