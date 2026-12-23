package io.github.amichne.kast.coordinator

import io.github.amichne.kast.coordinator.ide.HostExchange
import io.github.amichne.kast.coordinator.ide.HostFailure
import io.github.amichne.kast.coordinator.ide.HostOperation
import io.github.amichne.kast.coordinator.ide.HostSocketClient
import io.github.amichne.kast.coordinator.ide.HostedServicesObservation
import io.github.amichne.kast.coordinator.ide.WorkspaceLifecycleClient
import io.github.amichne.kast.coordinator.ide.configuredSemanticDeployment
import io.github.amichne.kast.coordinator.ide.observeRunningHostedServices
import io.github.amichne.kast.distribution.contract.configuration.ConfigurationSources
import io.github.amichne.kast.distribution.contract.configuration.ResolvedKastConfiguration
import io.github.amichne.kast.distribution.managed.canonicalRootFixture
import io.github.amichne.kast.kernel.Refinement
import java.nio.file.Path
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir

class ManagedDeploymentRequiredTest {
    @Test
    fun `selected IDEA without managed state grants no workspace lifecycle client`() {
        val configuration =
            ResolvedKastConfiguration.resolve(
                ConfigurationSources(environment = mapOf("KAST_INSTALL_IDEA_HOME" to "/unused/idea"))
            ) as Refinement.Refined
        assertEquals(
            WorkspaceLifecycleClient.Unavailable,
            installedWorkspaceLifecycleClient(Path.of("/unused/home"), configuration.value),
        )
        assertEquals(
            Refinement.Rejected(HostFailure.CONFIGURATION_REJECTED),
            configuredSemanticDeployment(Path.of("/unused/home"), configuration.value),
        )
        assertEquals(
            HostedServicesObservation.Rejected(HostFailure.CONFIGURATION_REJECTED),
            observeRunningHostedServices(Path.of("/unused/home"), configuration.value),
        )
    }

    @Test
    fun `home alone grants no semantic descriptor discovery`(@TempDir root: Path) {
        val workspace = canonicalRootFixture(root.toRealPath())
        assertEquals(
            HostExchange.Rejected(HostFailure.CONFIGURATION_REJECTED),
            HostSocketClient(root).query(workspace, HostOperation.Status),
        )
    }
}
