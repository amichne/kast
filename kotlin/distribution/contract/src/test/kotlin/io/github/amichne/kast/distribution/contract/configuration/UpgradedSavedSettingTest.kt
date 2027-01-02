package io.github.amichne.kast.distribution.contract.configuration

import io.github.amichne.kast.kernel.Refinement
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class UpgradedSavedSettingTest {
    @Test
    fun `settings saved by an upgraded 0_55_2 installation have no effect and keep the others`() {
        val resolved =
            ResolvedKastConfiguration.resolve(
                ConfigurationSources(
                    savedInstallation = removedSavedSettings.map { it to "/private/old" } + ("KAST_DEBUG" to "1")
                )
            )
        assertTrue(resolved is Refinement.Refined, resolved.toString())
        val configuration = (resolved as Refinement.Refined).value
        assertEquals(ConfigurationSwitch.ENABLED, configuration.debug)
        assertTrue(configuration.inspection().none { it.key in removedSavedSettings })
        assertTrue(configuration.launchEnvironment().variables.keys.none { it in removedSavedSettings })
    }

    @Test
    fun `a removed setting is unknown at every source where 0_55_2 did not save it`() {
        for (key in removedSavedSettings) {
            assertUnknown(key, ConfigurationSources(commandLine = listOf(key to "/private/old")))
            assertUnknown(key, ConfigurationSources(savedWorkspace = listOf(key to "/private/old")))
        }
        for (key in removedSavedSettings.filter { it.startsWith("KAST_") }) {
            assertUnknown(key, ConfigurationSources(environment = mapOf(key to "/private/old")))
        }
    }

    @Test
    fun `a removed read limit has no effect in both saved files and is unknown elsewhere`() {
        for (key in removedReadLimits) {
            val assignment = listOf(key to "1")
            for (sources in
                listOf(
                    ConfigurationSources(savedInstallation = assignment),
                    ConfigurationSources(savedWorkspace = assignment),
                )) {
                val resolved = ResolvedKastConfiguration.resolve(sources)
                assertTrue(resolved is Refinement.Refined, "$key: $resolved")
                val configuration = (resolved as Refinement.Refined).value
                assertTrue(configuration.inspection().none { it.key == key }, key)
                assertTrue(key !in configuration.launchEnvironment().variables, key)
            }
            assertUnknown(key, ConfigurationSources(environment = mapOf(key to "1")))
            assertUnknown(key, ConfigurationSources(commandLine = assignment))
        }
    }

    @Test
    fun `a name that 0_55_2 never saved is unknown at every source`() {
        for (key in listOf("KAST_OUTPUT_TOON", "KAST_ENABLE_APP_SERVER", "KAST_NOT_A_SETTING")) {
            val assignment = key to "/private/old"
            assertUnknown(key, ConfigurationSources(environment = mapOf(assignment)))
            assertUnknown(key, ConfigurationSources(commandLine = listOf(assignment)))
            assertUnknown(key, ConfigurationSources(savedInstallation = listOf(assignment)))
            assertUnknown(key, ConfigurationSources(savedWorkspace = listOf(assignment)))
        }
    }

    private fun assertUnknown(key: String, sources: ConfigurationSources) {
        val result = ResolvedKastConfiguration.resolve(sources)
        assertTrue(result is Refinement.Rejected, key)
        val failure = (result as Refinement.Rejected).failure
        assertEquals(ConfigurationFailure.UNKNOWN_KEY, failure.reason, key)
        assertEquals(key, failure.key)
        assertFalse(failure.toString().contains("/private/"))
    }

    private val removedReadLimits =
        listOf(
            "KAST_READ_HOST_FILE_CHARACTERS",
            "KAST_READ_HOST_CLASS_CANDIDATES",
            "KAST_READ_PROVIDER_OUTPUT_BYTES",
            "KAST_READ_PROVIDER_INVOCATION_MILLIS",
            "KAST_READ_PROVIDER_GRAPH_INVOCATION_MILLIS",
            "KAST_READ_PROCESS_INPUT_BYTES",
            "KAST_READ_PROCESS_OUTPUT_BYTES",
            "KAST_READ_PROCESS_TIMEOUT_MILLIS",
            "KAST_READ_MODEL_CACHED_GRADLE_MODELS",
            "KAST_READ_MODEL_PATH_CHARACTERS",
        )

    private val removedSavedSettings =
        listOf(
            "KAST_APP_SERVER_PUBLIC_ENDPOINT",
            "KAST_REAL_CODEX_EXECUTABLE",
            "KAST_CODEX_DESKTOP_EXECUTABLE",
            "CODEX_EXECUTABLE",
            "CODEX_HOME",
            "KAST_VERSION",
            "KAST_HOST_VERSION",
            "KAST_REPOSITORY",
            "KAST_RELEASE_BASE_URL",
            "KAST_INSTALL_IDEA_SEARCH_ROOT",
            "KAST_ASCII",
        )
}
