package io.github.amichne.kast.coordinator.ide

import io.github.amichne.kast.distribution.contract.configuration.ConfigurationPathSelection
import io.github.amichne.kast.distribution.contract.configuration.ResolvedKastConfiguration
import io.github.amichne.kast.kernel.Refinement
import java.nio.file.Path

/** Existing-reference reads keep the same managed ownership requirement as workspace preparation. */
internal fun configuredSemanticDeployment(
    home: Path,
    configuration: ResolvedKastConfiguration,
): Refinement<SelectedLifecycleDeployment, HostFailure> =
    when (val state = configuration.managedHeadlessState) {
        ConfigurationPathSelection.OwnerDefault -> Refinement.Rejected(HostFailure.CONFIGURATION_REJECTED)
        is ConfigurationPathSelection.Selected ->
            when (val idea = configuration.selectedIdeHome) {
                ConfigurationPathSelection.OwnerDefault -> Refinement.Rejected(HostFailure.CONFIGURATION_REJECTED)
                is ConfigurationPathSelection.Selected ->
                    when (
                        val selected =
                            selectLifecycleDeployment(
                                IdeLifecycleDeployment.Headless(
                                    state.path,
                                    configuration.hostIdleShutdown,
                                    configuration.hostMaxHeap,
                                    configuration.readLimits,
                                    configuration.gradleImportEnvironment,
                                ),
                                home,
                                idea.path,
                            )
                    ) {
                        is Refinement.Rejected -> Refinement.Rejected(HostFailure.CONFIGURATION_REJECTED)
                        is Refinement.Refined -> selected
                    }
            }
    }

internal fun admitSemanticDeployment(
    deployment: SelectedLifecycleDeployment,
    descriptor: HostDescriptor,
): Refinement<HostDescriptor, HostFailure> {
    val rejected = Refinement.Rejected(HostFailure.DESCRIPTOR_REJECTED)
    val application = descriptor.application ?: return rejected
    val identity = application.runtimeIdentity
    return when (deployment) {
        is SelectedLifecycleDeployment.Headless ->
            if (
                managedIdentityMatches(deployment.installation, identity) &&
                    deployment.gradleEnvironment.matches(application.gradleImportEnvironmentIdentity) &&
                    identity.pid == descriptor.hostPid
            )
                Refinement.Refined(descriptor)
            else rejected
    }
}
