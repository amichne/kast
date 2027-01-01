package io.github.amichne.kast.coordinator.ide

import io.github.amichne.kast.coordinator.CoordinatorInstallationState
import io.github.amichne.kast.coordinator.CoordinatorServiceGeneration
import io.github.amichne.kast.coordinator.InstalledCoordinatorConfiguration
import io.github.amichne.kast.coordinator.InstalledWorkspacePreparation
import io.github.amichne.kast.coordinator.WorkspaceEnrollmentStore
import io.github.amichne.kast.coordinator.enroll
import io.github.amichne.kast.distribution.contract.HostedServiceStatus
import io.github.amichne.kast.kernel.Refinement
import io.github.amichne.kast.protocol.contract.HostedCompatibilityDocument
import io.github.amichne.kast.protocol.wire.CanonicalHostedContract
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.attribute.PosixFilePermissions
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertInstanceOf
import org.junit.jupiter.api.Test

/** Real local transport proves admission/effect ordering; it does not establish native compiler behavior. */
class HostedCompatibilityExchangeTest {
    private val json = Json { encodeDefaults = true }
    private val fixture = HostedSocketExchangeFixture()
    private val compatibility =
        HostedCompatibilityDocument(
            ideBuild = "263.1.1",
            kotlinPluginBuild = "263.1.1-IJ",
            hostedPluginVersion = "0.49.0",
            hostedContract = CanonicalHostedContract.document,
        )

    @Test
    fun `registered host status admits live evidence after an independent one shot client query`() {
        fixture.exchange(listOf("DESCRIBE", "DESCRIBE"), compatibility) { oneShot, root, deployment ->
            assertInstanceOf(HostExchange.Received::class.java, oneShot.query(root, HostOperation.Status))
            val preparation = installedPreparation(root.path, deployment)
            try {
                val status =
                    assertInstanceOf(
                        HostedServiceStatus.Compatible::class.java,
                        preparation.hostedServices(root.path.resolve("installation/config/workspaces.json")).single(),
                    )
                assertEquals(root.path.toString(), status.root)
                assertEquals("00000000-0000-0000-0000-000000000002", status.host)
                assertEquals(ProcessHandle.current().pid(), status.hostPid)
                assertEquals("0.49.0", status.hostedPluginVersion)
            } finally {
                runBlocking { preparation.operations.close() }
            }
        }
    }

    @Test
    fun `registered host status preserves actual incompatible contract and host provenance`() {
        val changed =
            compatibility.copy(
                hostedContract = compatibility.hostedContract.copy(wireSchemaDigest = "sha256:" + "0".repeat(64))
            )
        fixture.exchange(listOf("DESCRIBE"), changed) { _, root, deployment ->
            val preparation = installedPreparation(root.path, deployment)
            try {
                val status =
                    assertInstanceOf(
                        HostedServiceStatus.Incompatible::class.java,
                        preparation.hostedServices(root.path.resolve("installation/config/workspaces.json")).single(),
                    )
                assertEquals(root.path.toString(), status.root)
                assertEquals("0.49.0", status.hostedPluginVersion)
                val mismatch =
                    assertInstanceOf(
                        io.github.amichne.kast.distribution.contract.HostedCompatibilityStatusFailure.Mismatch::class
                            .java,
                        status.failure,
                    )
                assertEquals(
                    io.github.amichne.kast.distribution.contract.HostedCompatibilityStatusField.WIRE_SCHEMA_DIGEST,
                    mismatch.field,
                )
                assertEquals(listOf("sha256:" + "0".repeat(64)), mismatch.observed)
            } finally {
                runBlocking { preparation.operations.close() }
            }
        }
    }

    private fun installedPreparation(home: Path, deployment: ManagedDeploymentFixture): InstalledWorkspacePreparation {
        val installation = Files.createDirectory(home.resolve("installation"))
        for (name in listOf("bin", "lib", "share")) Files.createDirectory(installation.resolve(name))
        val executable = Files.writeString(installation.resolve("bin/kast"), "#!/bin/sh\nexit 0\n")
        Files.setPosixFilePermissions(executable, PosixFilePermissions.fromString("rwx------"))
        val registry = WorkspaceEnrollmentStore(installation.resolve("config/workspaces.json"))
        assertInstanceOf(Refinement.Refined::class.java, registry.enroll(home))
        val options =
            (InstalledCoordinatorConfiguration.admit(
                    executable,
                    home,
                    mapOf(
                        "KAST_INSTALL_IDEA_HOME" to deployment.idea.toString(),
                        "KAST_MANAGED_HEADLESS_STATE" to deployment.state.toString(),
                    ),
                ) as Refinement.Refined)
                .value
        val owner =
            (CoordinatorInstallationState.admitSemantic(installation, CoordinatorServiceGeneration.fresh())
                    as Refinement.Refined)
                .value
        return InstalledWorkspacePreparation(options.userHome, options.configuration, owner.installationId.value)
    }

    @Test
    fun `different implementation version is retained and operation follows admitted describe`() {
        fixture.exchange(listOf("DESCRIBE", "CLASS_LOOKUP"), compatibility) { client, root, _ ->
            assertInstanceOf(HostExchange.HostRejected::class.java, client.query(root, classes()))
            val observed =
                assertInstanceOf(HostedServiceObservation.Compatible::class.java, client.latestObservation(root))
            assertEquals("0.49.0", observed.compatibility.provenance.version.value)
            assertEquals(CanonicalHostedContract.required, observed.compatibility.hostedContract)
        }
    }

    @Test
    fun `schema contract mismatch rejects before semantic dispatch with exact failure retained`() {
        val changed =
            compatibility.copy(
                hostedContract = compatibility.hostedContract.copy(wireSchemaDigest = "sha256:" + "0".repeat(64))
            )
        fixture.exchange(listOf("DESCRIBE"), changed) { client, root, _ ->
            assertEquals(
                HostExchange.Rejected(HostFailure.COMPATIBILITY_REJECTED),
                client.query(root, classes()),
            )
            val observed =
                assertInstanceOf(HostedServiceObservation.Incompatible::class.java, client.latestObservation(root))
            assertEquals("0.49.0", observed.provenance.version.value)
            val mismatch =
                assertInstanceOf(
                    io.github.amichne.kast.protocol.contract.IdeHostCompatibilityFailure.Mismatch::class.java,
                    observed.compatibilityFailure,
                )
            assertEquals(
                io.github.amichne.kast.protocol.contract.IdeHostCompatibilityField.WIRE_SCHEMA_DIGEST,
                mismatch.mismatch.field,
            )
        }
    }

    @Test
    fun `socket successor after describe cannot receive an operation under prior admission`() {
        fixture.exchange(listOf("DESCRIBE"), compatibility, replaceSocketBeforeDescribeReply = true) { client, root, _
            ->
            assertEquals(
                HostExchange.Rejected(HostFailure.DESCRIPTOR_REJECTED),
                client.query(root, classes()),
            )
            assertInstanceOf(HostedServiceObservation.Unavailable::class.java, client.latestObservation(root))
        }
    }

    @Test
    fun `older host missing contract evidence is rejected before semantic dispatch`() {
        fixture.exchange(listOf("DESCRIBE"), compatibility, omitEvidence = true) { client, root, _ ->
            assertEquals(
                HostExchange.Rejected(HostFailure.RESPONSE_REJECTED),
                client.query(root, classes()),
            )
            assertInstanceOf(HostedServiceObservation.Unavailable::class.java, client.latestObservation(root))
        }
    }

    private fun classes() = HostOperation.Classes((HostClassName.parse("Main") as Refinement.Refined).value)
}
