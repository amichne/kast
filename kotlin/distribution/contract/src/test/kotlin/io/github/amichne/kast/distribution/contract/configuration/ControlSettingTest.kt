package io.github.amichne.kast.distribution.contract.configuration

import io.github.amichne.kast.kernel.Refinement
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class ControlSettingTest {
    private val machine = ControlSetting.entries.associate { it.key to "value of ${it.name}" }

    @Test
    fun `the settings of a baseline command change nothing for the product that inherits them`() {
        val tuned = mapOf("KAST_DEBUG" to "1")
        val with = admitted(ConfigurationSources(environment = tuned + machine))
        val without = admitted(ConfigurationSources(environment = tuned))
        assertEquals(without.inspection(), with.inspection())
        assertEquals(without.launchEnvironment().variables, with.launchEnvironment().variables)
        for (child in ConfigurationChild.entries) {
            assertEquals(without.childIdentityInputs(child), with.childIdentityInputs(child))
        }
    }

    @Test
    fun `an empty setting of a baseline command is ignored too`() {
        val _ = admitted(ConfigurationSources(environment = machine.mapValues { "" }))
    }

    @Test
    fun `a misspelled setting still fails`() {
        assertEquals(
            ConfigurationRejection("KAST_BASELINE_X", ConfigurationFailure.UNKNOWN_KEY),
            refused(ConfigurationSources(environment = machine + ("KAST_BASELINE_X" to "1"))),
        )
    }

    @Test
    fun `another source cannot hold a setting of a baseline command`() {
        for (setting in ControlSetting.entries) {
            val assignment = listOf(setting.key to "x")
            val expected = ConfigurationRejection(setting.key, ConfigurationFailure.ENVIRONMENT_ONLY)
            assertEquals(expected, refused(ConfigurationSources(savedInstallation = assignment)))
            assertEquals(expected, refused(ConfigurationSources(savedWorkspace = assignment)))
            assertEquals(expected, refused(ConfigurationSources(commandLine = assignment)))
        }
    }

    @Test
    fun `the published catalogue describes each setting and hides the credential`() {
        val declared = KastConfigurationCatalogue.declarations.associateBy { it.key }
        for (setting in ControlSetting.entries) {
            assertEquals(listOf(ConfigurationSource.PROCESS_ENVIRONMENT), declared.getValue(setting.key).sources)
        }
        val hidden = declared.values.filter { it.disclosure == ConfigurationDisclosure.SECRET_PRESENCE }.map { it.key }
        assertTrue(hidden.containsAll(listOf("KAST_BASELINE_USER", "KAST_BASELINE_TOKEN")), hidden.toString())
    }

    private fun admitted(sources: ConfigurationSources): ResolvedKastConfiguration =
        when (val result = ResolvedKastConfiguration.resolve(sources)) {
            is Refinement.Refined -> result.value
            is Refinement.Rejected -> error("Unexpected ${result.failure}")
        }

    private fun refused(sources: ConfigurationSources): ConfigurationRejection =
        when (val result = ResolvedKastConfiguration.resolve(sources)) {
            is Refinement.Rejected -> result.failure
            is Refinement.Refined -> error("Unexpected admitted configuration")
        }
}
