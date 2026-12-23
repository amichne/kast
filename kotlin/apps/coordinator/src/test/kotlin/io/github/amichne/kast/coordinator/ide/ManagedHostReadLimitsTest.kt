package io.github.amichne.kast.coordinator.ide

import io.github.amichne.kast.distribution.contract.configuration.ConfigurationSources
import io.github.amichne.kast.distribution.contract.configuration.ResolvedKastConfiguration
import io.github.amichne.kast.distribution.managed.ManagedHeadlessLaunch
import io.github.amichne.kast.kernel.ReadLimitParameter
import io.github.amichne.kast.kernel.ReadLimits
import io.github.amichne.kast.kernel.Refinement
import io.github.amichne.kast.platform.process.HostChild
import io.github.amichne.kast.protocol.contract.IdeLifecycleFailure
import java.nio.file.Path
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir

/** The managed Host starts with a cleared environment, so its launch options must carry the configured read limits. */
class ManagedHostReadLimitsTest {
    @Test
    fun `the Host admits each read limit that the configuration resolves`(@TempDir directory: Path) {
        val fixture = ManagedDeploymentFixture(directory.toRealPath())
        val limits =
            mapOf(
                ReadLimitParameter.MODEL_SOURCE_ROOTS_PER_MODULE to 512,
                // These two are valid only together.
                ReadLimitParameter.SEMANTIC_MILLIS to 40_000,
                ReadLimitParameter.HOST_QUERY_MILLIS to 40_000,
                ReadLimitParameter.HOST_CONNECTION_MILLIS to 41_000,
                ReadLimitParameter.CLIENT_EXCHANGE_MILLIS to 42_000,
            )
        val launched = launchOptions(fixture, limits.mapKeys { it.key.environmentKey }.mapValues { "${it.value}" })
        val admitted = hostLimits(launched)
        val expected = ReadLimitParameter.entries.associateWith { limits[it] ?: it.defaultValue }
        assertEquals(expected, admitted.values.associate { it.parameter to it.value })
        assertEquals(limits.size, launched.size)
    }

    @Test
    fun `default read limits add no launch option`(@TempDir directory: Path) {
        val fixture = ManagedDeploymentFixture(directory.toRealPath())
        assertEquals(emptyList<String>(), launchOptions(fixture, emptyMap()))
    }

    private fun launchOptions(fixture: ManagedDeploymentFixture, settings: Map<String, String>): List<String> {
        val paths =
            mapOf(
                "KAST_INSTALL_IDEA_HOME" to fixture.idea.toString(),
                "KAST_MANAGED_HEADLESS_STATE" to fixture.state.toString(),
            )
        val configuration =
            (ResolvedKastConfiguration.resolve(ConfigurationSources(environment = paths + settings))
                    as Refinement.Refined)
                .value
        val deployment =
            (configuredSemanticDeployment(fixture.home, configuration) as Refinement.Refined).value
                as SelectedLifecycleDeployment.Headless
        val options = mutableListOf<String>()
        val platform =
            object : IdeLaunchPlatform {
                override fun startManaged(
                    specification: ManagedHeadlessLaunch
                ): Refinement<HostChild, IdeLifecycleFailure> {
                    options += specification.options.lines()
                    return Refinement.Rejected(IdeLifecycleFailure.LAUNCH_FAILED)
                }
            }
        assertEquals(
            Refinement.Rejected(IdeLifecycleFailure.LAUNCH_FAILED),
            launchManagedHeadless(deployment, platform),
        )
        return options.filter { it.startsWith(READ_LIMIT_OPTION) }
    }

    /** Reads the options with the parser that the Host uses for its JVM properties. */
    private fun hostLimits(options: List<String>): ReadLimits {
        val properties = options.associate { it.removePrefix("-D").substringBefore('=') to it.substringAfter('=') }
        return (ReadLimits.resolve(properties = properties) as Refinement.Refined).value
    }

    private companion object {
        const val READ_LIMIT_OPTION = "-Dkast.read."
    }
}
