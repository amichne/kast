package io.github.amichne.kast.distribution.contract.configuration

import io.github.amichne.kast.kernel.Refinement
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertInstanceOf
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class KastConfigurationResolutionTest {
    @Test
    fun `managed headless state stays explicit across child launch and rejects relative input`() {
        val key = "KAST_MANAGED_HEADLESS_STATE"
        val resolved = admitted(ConfigurationSources(environment = mapOf(key to "/kast/state")))
        assertEquals("/kast/state", resolved.childIdentityInputs(ConfigurationChild.COORDINATOR)[key])
        assertEquals(
            ConfigurationFailure.INVALID_PATH,
            rejected(ConfigurationSources(environment = mapOf(key to "relative"))).reason,
        )
    }

    @Test
    fun `workspace wait admits saved indefinite and explicit bounded policies while rejecting malformed overrides`() {
        val key = "KAST_WORKSPACE_PREPARATION_WAIT"
        val indefinite = admitted(ConfigurationSources(savedWorkspace = listOf(key to "indefinite")))
        assertEquals(io.github.amichne.kast.kernel.ElapsedTimeAllowance.Unlimited, indefinite.workspacePreparationWait)
        val bounded =
            admitted(
                ConfigurationSources(savedWorkspace = listOf(key to "indefinite"), commandLine = listOf(key to "1250"))
            )
        assertEquals(1250, bounded.workspacePreparationWait.protocolMillis())
        for (raw in listOf("", "0", "-1", "infinite", "99999999999999999999999")) {
            val failure =
                rejected(
                    ConfigurationSources(environment = mapOf(key to raw), savedWorkspace = listOf(key to "indefinite"))
                )
            assertEquals(ConfigurationFailure.INVALID_VALUE, failure.reason)
            assertEquals(key, failure.key)
        }
    }

    @Test
    fun `semantic fixtures default off and remain a build setting without runtime children`() {
        val setting = KastConfigurationCatalogue.declarations.single { it.key == "KAST_SEMANTIC_FIXTURES" }
        assertEquals(ConfigurationScope.BUILD, setting.scope)
        assertEquals(ConfigurationMutability.BUILD_SETTING, setting.mutability)
        assertEquals(":build-logic", setting.owner)
        assertEquals("false", setting.defaultValue)
        assertEquals(ConfigurationSyntax.OWNER_INPUT, setting.syntax)
        assertTrue(setting.children.isEmpty())
    }

    @Test
    fun `Java home keeps canonical authority and explicit source precedence`() {
        val resolved =
            admitted(
                ConfigurationSources(
                    environment = mapOf("KAST_GRADLE_JAVA_HOME" to "/java0"),
                    savedInstallation = listOf("KAST_GRADLE_JAVA_HOME" to "/java1"),
                    savedWorkspace = listOf("KAST_GRADLE_JAVA_HOME" to "/java0"),
                    commandLine = listOf("KAST_GRADLE_JAVA_HOME" to "/java1"),
                )
            )
        assertEquals("/java1", resolved.inspection().single { it.key == "KAST_GRADLE_JAVA_HOME" }.value)
        val entry = resolved.inspection().single { it.key == "KAST_GRADLE_JAVA_HOME" }
        assertEquals(ConfigurationSource.COMMAND_LINE, entry.source)
        assertEquals(
            listOf(
                ConfigurationSource.PROCESS_ENVIRONMENT,
                ConfigurationSource.SAVED_WORKSPACE,
                ConfigurationSource.SAVED_INSTALLATION,
            ),
            entry.overriddenSources,
        )
    }

    @Test
    fun `explicit malformed assignments never fall through to valid lower precedence`() {
        for (value in listOf("", "255m", "8G", "2147483648m", "1g\n")) {
            assertInstanceOf(
                Refinement.Rejected::class.java,
                ResolvedKastConfiguration.resolve(
                    ConfigurationSources(
                        environment = mapOf("KAST_READ_HOST_REFERENCE_ENTRIES" to value),
                        savedInstallation = listOf("KAST_READ_HOST_REFERENCE_ENTRIES" to "8"),
                    )
                ),
            )
        }
    }

    @Test
    fun `unknown duplicate unsupported and test-only assignments reject without values`() {
        val cases =
            listOf(
                ConfigurationSources(environment = mapOf("KAST_UNKNOWN" to "private-value")) to
                    ConfigurationFailure.UNKNOWN_KEY,
                ConfigurationSources(
                    savedInstallation =
                        listOf("KAST_READ_HOST_REFERENCE_ENTRIES" to "1", "KAST_READ_HOST_REFERENCE_ENTRIES" to "2")
                ) to ConfigurationFailure.DUPLICATE_ASSIGNMENT,
                ConfigurationSources(savedWorkspace = listOf("KAST_INSTALL_ROOT" to "/fixture")) to
                    ConfigurationFailure.UNSUPPORTED_SOURCE,
                ConfigurationSources(environment = mapOf("KAST_INSTALL_PROCESS_KILL_COMMAND" to "/fixture/kill")) to
                    ConfigurationFailure.TEST_ONLY_INPUT,
            )
        for ((sources, expected) in cases) {
            val result = rejected(sources)
            assertEquals(expected, result.reason)
            assertFalse(result.toString().contains("private-value"))
        }
    }

    @Test
    fun `child identity preserves read limit and explicitly delegated environment only`() {
        val resolved =
            admitted(
                ConfigurationSources(
                    environment =
                        mapOf(
                            "KAST_READ_HOST_REFERENCE_ENTRIES" to "8",
                            "KAST_GRADLE_IMPORT_VARIABLES" to "REPOSITORY_TOKEN",
                            "REPOSITORY_TOKEN" to "private-value",
                            "UNSELECTED_TOKEN" to "unselected-value",
                            "GRADLE_USER_HOME" to "/fixture/gradle",
                        )
                )
            )
        val coordinator = resolved.childIdentityInputs(ConfigurationChild.COORDINATOR)
        assertEquals("8", coordinator["KAST_READ_HOST_REFERENCE_ENTRIES"])
        assertEquals("<present>", coordinator["GRADLE_USER_HOME"])
        assertEquals("<present>", coordinator["REPOSITORY_TOKEN"])
        assertFalse(coordinator.containsKey("UNSELECTED_TOKEN"))
        assertFalse(resolved.inspection().toString().contains("private-value"))
        assertFalse(resolved.toString().contains("private-value"))
        assertEquals("8", resolved.childIdentityInputs(ConfigurationChild.SIDECAR)["KAST_READ_HOST_REFERENCE_ENTRIES"])
    }

    @Test
    fun `missing or reserved delegated variable fails before child launch`() {
        for (names in listOf("MISSING_TOKEN", "JAVA_TOOL_OPTIONS", "KAST_READ_HOST_REFERENCE_ENTRIES", "A,A")) {
            assertEquals(
                ConfigurationFailure.DELEGATED_ENVIRONMENT_REJECTED,
                rejected(ConfigurationSources(environment = mapOf("KAST_GRADLE_IMPORT_VARIABLES" to names))).reason,
            )
        }
    }

    @Test
    fun `catalogue is deterministic unique and projects read limit default from its owner`() {
        val catalogue = KastConfigurationCatalogue.declarations
        assertEquals(catalogue.map { it.key }.sorted(), catalogue.map { it.key })
        assertEquals(catalogue.size, catalogue.map { it.key }.toSet().size)
        val limit = catalogue.single { it.key == "KAST_READ_HOST_REFERENCE_ENTRIES" }
        assertEquals("16384", limit.defaultValue)
        assertTrue(ConfigurationChild.COORDINATOR in limit.children)
    }

    @Test
    fun `resolved snapshot cannot be changed by editing caller environment`() {
        val inputs = mutableMapOf("KAST_READ_HOST_REFERENCE_ENTRIES" to "8", "KAST_OPTS" to "-Dsecret=private-value")
        val resolved = admitted(ConfigurationSources(environment = inputs))
        inputs["KAST_READ_HOST_REFERENCE_ENTRIES"] = "1"
        assertEquals("8", resolved.inspection().single { it.key == "KAST_READ_HOST_REFERENCE_ENTRIES" }.value)
        assertEquals(
            "8",
            resolved.childIdentityInputs(ConfigurationChild.COORDINATOR)["KAST_READ_HOST_REFERENCE_ENTRIES"],
        )
        assertFalse(resolved.inspection().toString().contains("private-value"))
        assertFalse(resolved.childIdentityInputs(ConfigurationChild.COORDINATOR).containsKey("KAST_OPTS"))
    }

    @Test
    fun `version owned runtime directories reject workspace overrides at source admission`() {
        for (key in listOf("KAST_RUNTIME_DIRECTORY")) {
            val resolution =
                ResolvedKastConfiguration.resolve(
                    ConfigurationSources(savedWorkspace = listOf(key to "/another/workspace-owned-directory"))
                )
            assertTrue(resolution is Refinement.Rejected, "$key incorrectly admits workspace ownership")
            assertEquals(ConfigurationFailure.UNSUPPORTED_SOURCE, (resolution as Refinement.Rejected).failure.reason)
            assertEquals(
                ConfigurationScope.INSTALLATION,
                KastConfigurationCatalogue.declarations.single { it.key == key }.scope,
            )
        }
    }

    private fun admitted(sources: ConfigurationSources): ResolvedKastConfiguration =
        when (val result = ResolvedKastConfiguration.resolve(sources)) {
            is Refinement.Refined -> result.value
            is Refinement.Rejected -> error("Unexpected ${result.failure}")
        }

    private fun rejected(sources: ConfigurationSources): ConfigurationRejection =
        when (val result = ResolvedKastConfiguration.resolve(sources)) {
            is Refinement.Rejected -> result.failure
            is Refinement.Refined -> error("Unexpected admitted configuration")
        }
}
