package io.github.amichne.kast.cli.direct

import io.github.amichne.kast.coordinator.DaemonOperationFailure
import io.github.amichne.kast.coordinator.DaemonOperationInputFailure
import io.github.amichne.kast.coordinator.DaemonOperationProtocolFailure
import io.github.amichne.kast.coordinator.DaemonRuntimeSettingsFailure
import io.github.amichne.kast.coordinator.ide.HostFailure
import io.github.amichne.kast.coordinator.query.PublicToolParameter
import io.github.amichne.kast.coordinator.query.PublicToolRule
import io.github.amichne.kast.coordinator.runtime.WorkspaceDemandCause
import io.github.amichne.kast.coordinator.runtime.WorkspacePreparationFailure
import io.github.amichne.kast.distribution.contract.WorkspaceConfigurationConflict
import io.github.amichne.kast.distribution.contract.configuration.ConfigurationSource
import io.github.amichne.kast.distribution.managed.CanonicalRootFailure
import io.github.amichne.kast.protocol.contract.GradleImportFailureCause
import io.github.amichne.kast.protocol.contract.GradleImportFailureLocation
import io.github.amichne.kast.protocol.contract.GradleImportRejection
import io.github.amichne.kast.protocol.contract.GradleJvmRejection
import io.github.amichne.kast.protocol.contract.GradleJvmRejectionReason
import io.github.amichne.kast.protocol.contract.GradleJvmSource
import io.github.amichne.kast.protocol.contract.IdeLifecycleFailure
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class ManagedPreparationRejectionTest {
    @Serializable private data class ExpectedJvm(val reason: String, val source: String)

    @Serializable
    private data class Cause(
        val type: String,
        val reason: String,
        @kotlinx.serialization.SerialName("gradle_jvm") val gradleJvm: ExpectedJvm,
    )

    @Serializable private data class Failure(val type: String, val id: String, val cause: Cause)

    @Serializable
    private data class Rejection(val status: String, val boundary: String, val failure: Failure, val recovery: String)

    @Test
    fun `invalid JDK and unsupported Java call for distinct changes to the selected property`() {
        val invalid = recovery(GradleJvmRejectionReason.DECLARED_HOME_INVALID, GradleJvmSource.GRADLE_PROPERTY)
        assertTrue(invalid.contains("org.gradle.java.home"))
        assertTrue(invalid.contains("bin/javac"))
        val incompatible = recovery(GradleJvmRejectionReason.DECLARED_JAVA_UNSUPPORTED, GradleJvmSource.GRADLE_PROPERTY)
        assertTrue(incompatible.contains("org.gradle.java.home"))
        assertTrue(incompatible.contains("Gradle wrapper"))
        assertFalse(incompatible.contains("bin/javac"))
        val local = recovery(GradleJvmRejectionReason.DECLARED_HOME_INVALID, GradleJvmSource.LOCAL_PROPERTY)
        assertTrue(local.contains("java.home in .gradle/config.properties"))
        assertFalse(local.contains("org.gradle.java.home"))
    }

    @Test
    fun `missing local JDK recommends installing one or declaring the property`() {
        val missing = recovery(GradleJvmRejectionReason.NO_COMPATIBLE_LOCAL_JDK, GradleJvmSource.DISCOVERY)
        assertTrue(missing.contains("Install a JDK"))
        assertTrue(missing.contains("org.gradle.java.home"))
    }

    @Test
    fun `registration and inspection failures keep distinct corrective actions`() {
        val ambiguous = recovery(GradleJvmRejectionReason.AMBIGUOUS_SDK_REGISTRATION, GradleJvmSource.DISCOVERY)
        val conflict = recovery(GradleJvmRejectionReason.SDK_NAME_CONFLICT, GradleJvmSource.DISCOVERY)
        val unknown = recovery(GradleJvmRejectionReason.HOME_NOT_INSPECTED, GradleJvmSource.LOCAL_PROPERTY)
        assertTrue(ambiguous.contains("Multiple SDKs"))
        assertTrue(conflict.contains("SDK name"))
        assertTrue(unknown.contains("readable JDK"))
    }

    @Serializable private data class LegacyCause(val type: String, val reason: String)

    @Serializable private data class LegacyFailure(val type: String, val id: String, val cause: LegacyCause)

    @Serializable
    private data class LegacyRejection(val status: String, val boundary: String, val failure: LegacyFailure)

    @Test
    fun `unrelated and legacy failures gain no JVM evidence or advice`() {
        for (reason in listOf(IdeLifecycleFailure.TRUST_REQUIRED, IdeLifecycleFailure.GRADLE_JVM_UNAVAILABLE)) {
            val encoded = rejection(WorkspaceDemandCause.Lifecycle(reason))
            val failure = LegacyFailure("WORKSPACE", "request", LegacyCause("LIFECYCLE", reason.name))
            val expected = LegacyRejection("REJECTED", "MANAGED_PREPARATION", failure)
            assertEquals(expected, Json.decodeFromString<LegacyRejection>(encoded))
        }
    }

    @Serializable private data class ExpectedLocation(val file: String, val line: Int)

    @Serializable
    private data class ExpectedImport(
        val cause: String,
        val log: String,
        val location: ExpectedLocation? = null,
        val message: String? = null,
    )

    @Serializable
    private data class ImportCause(
        val type: String,
        val reason: String,
        @kotlinx.serialization.SerialName("gradle_import") val gradleImport: ExpectedImport,
    )

    @Serializable private data class ImportFailure(val type: String, val id: String, val cause: ImportCause)

    @Serializable
    private data class ImportRejection(
        val status: String,
        val boundary: String,
        val failure: ImportFailure,
        val recovery: String,
    )

    @Test
    fun `an import failure prints the Gradle cause the log path and a next action for every cause`() {
        val actions =
            GradleImportFailureCause.entries.map { cause ->
                val printed =
                    Json.decodeFromString<ImportRejection>(
                        importRejection(GradleImportRejection(cause, LOG, null, "why"))
                    )
                val expected =
                    ImportCause("LIFECYCLE", "IMPORT_FAILED", ExpectedImport(cause.name, LOG, message = "why"))
                assertEquals(ImportFailure("WORKSPACE", "request", expected), printed.failure)
                printed.recovery
            }
        assertEquals(actions.size, actions.toSet().size)
        val located =
            GradleImportRejection(
                GradleImportFailureCause.BUILD_FAILED,
                LOG,
                GradleImportFailureLocation("app/build.gradle.kts", 6),
            )
        val printed = Json.decodeFromString<ImportRejection>(importRejection(located))
        assertEquals(ExpectedLocation("app/build.gradle.kts", 6), printed.failure.cause.gradleImport.location)
        assertTrue(printed.recovery.contains("app/build.gradle.kts:6"))
    }

    @Test
    fun `an unexplained import and a missing wrapper still name a next action`() {
        val expected =
            mapOf(
                IdeLifecycleFailure.IMPORT_FAILED to "idea.log",
                IdeLifecycleFailure.GRADLE_DISTRIBUTION_UNAVAILABLE to "gradle-wrapper.properties",
            )
        for ((reason, action) in expected) {
            val printed = Json.parseToJsonElement(rejection(WorkspaceDemandCause.Lifecycle(reason))).jsonObject
            assertTrue(printed.getValue("recovery").jsonPrimitive.content.contains(action))
        }
    }

    private fun importRejection(rejection: GradleImportRejection) =
        rejection(WorkspaceDemandCause.Lifecycle(IdeLifecycleFailure.IMPORT_FAILED, gradleImport = rejection))

    @Test
    fun `every preparation failure prints SCREAMING discriminators and snake fields`() {
        val printed = preparationFailures().map { managedPreparationRejected(it).document.value }
        val discriminators = printed.flatMap { text ->
            Regex(""""type":"([^"]*)"""").findAll(text).map { it.groupValues[1] }.toList()
        }
        assertEquals(
            listOf(
                "PROTOCOL",
                "ROOT",
                "INPUT",
                "SCHEMA_MISMATCH",
                "INPUT",
                "CONSTRAINT",
                "INPUT",
                "RUNTIME_SETTINGS",
                "CAPACITY_EXCEEDED",
                "PREPARATION",
                "WORKSPACE",
                "HOST_CHANGED",
                "MANAGED_WORKSPACE",
                "GRADLE_IMPORT_SELECTION",
                "HOST",
            ),
            discriminators,
        )
        assertTrue(printed[3].contains(""""first_parameter":"SOURCE_WORD","remaining_parameters":["LOCATION_FILE"]"""))
        assertTrue(printed[7].contains(""""requested_names":[":a"],"selected_names":[":b"]"""))
    }

    private fun preparationFailures() =
        listOf(
            DaemonOperationFailure.Protocol(DaemonOperationProtocolFailure.UNAVAILABLE),
            DaemonOperationFailure.Root(CanonicalRootFailure.ROOT_MARKER_NOT_FOUND),
            DaemonOperationFailure.Input(DaemonOperationInputFailure.SchemaMismatch),
            DaemonOperationFailure.Input(
                DaemonOperationInputFailure.Constraint(
                    PublicToolParameter.SOURCE_WORD,
                    setOf(PublicToolParameter.LOCATION_FILE),
                    PublicToolRule.SIMPLE_NAME,
                )
            ),
            DaemonOperationFailure.Input(
                DaemonOperationInputFailure.RuntimeSettings(DaemonRuntimeSettingsFailure.CapacityExceeded)
            ),
            DaemonOperationFailure.Preparation(WorkspacePreparationFailure.entries.first()),
            DaemonOperationFailure.Workspace("request", WorkspaceDemandCause.HostChanged),
            DaemonOperationFailure.ManagedWorkspace(
                WorkspaceConfigurationConflict.GradleSelection(
                    listOf(":a"),
                    listOf(":b"),
                    ConfigurationSource.COMMAND_LINE,
                )
            ),
            DaemonOperationFailure.Host(HostFailure.HOST_UNAVAILABLE),
        )

    private fun recovery(reason: GradleJvmRejectionReason, source: GradleJvmSource): String {
        val cause =
            WorkspaceDemandCause.Lifecycle(
                IdeLifecycleFailure.GRADLE_JVM_UNAVAILABLE,
                GradleJvmRejection(reason, source),
            )
        val document = Json.decodeFromString<Rejection>(rejection(cause))
        assertEquals("REJECTED", document.status)
        assertEquals("MANAGED_PREPARATION", document.boundary)
        val expected = Cause("LIFECYCLE", "GRADLE_JVM_UNAVAILABLE", ExpectedJvm(reason.name, source.name))
        assertEquals(Failure("WORKSPACE", "request", expected), document.failure)
        return document.recovery
    }

    private fun rejection(cause: WorkspaceDemandCause) =
        managedPreparationRejected(DaemonOperationFailure.Workspace("request", cause)).document.value

    private companion object {
        const val LOG = "/state/log/idea.log"
    }
}
