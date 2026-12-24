package io.github.amichne.kast.distribution.contract.configuration

import io.github.amichne.kast.kernel.Refinement
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test

class ChildConfigurationProvenanceTest {
    @Test
    fun `coordinator identity covers saved assignments without upgrading their provenance or exposing a value`() {
        val configuration =
            (ResolvedKastConfiguration.resolve(
                    ConfigurationSources(
                        environment =
                            mapOf("KAST_CONFIGURATION_FILE" to "/tmp/settings.json", "SELECTED_CREDENTIAL" to "secret"),
                        savedInstallation =
                            listOf(
                                "KAST_READ_HOST_REFERENCE_ENTRIES" to "2048",
                                "KAST_GRADLE_IMPORT_VARIABLES" to "SELECTED_CREDENTIAL",
                            ),
                    )
                ) as Refinement.Refined)
                .value
        val coordinator = configuration.childIdentityInputs(ConfigurationChild.COORDINATOR)
        assertEquals("/tmp/settings.json", coordinator["KAST_CONFIGURATION_FILE"])
        assertEquals("SELECTED_CREDENTIAL", coordinator["KAST_GRADLE_IMPORT_VARIABLES"])
        assertEquals("<present>", coordinator["SELECTED_CREDENTIAL"])
        assertEquals(
            ConfigurationSource.SAVED_INSTALLATION,
            configuration.inspection().single { it.key == "KAST_READ_HOST_REFERENCE_ENTRIES" }.source,
        )
    }
}
