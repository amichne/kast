package io.github.amichne.kast.coordinator.ide

import io.github.amichne.kast.kernel.Refinement
import io.github.amichne.kast.protocol.contract.HostedCompatibilityDocument
import io.github.amichne.kast.protocol.contract.HostedContractDocument
import io.github.amichne.kast.protocol.contract.IdeHostBuildIdentity
import io.github.amichne.kast.protocol.contract.IdeHostRuntimeIdentity
import io.github.amichne.kast.protocol.contract.IdeHostStopRequirement
import io.github.amichne.kast.protocol.contract.IdeLifecycleCapabilityName
import io.github.amichne.kast.protocol.contract.IdeLifecycleCommand
import io.github.amichne.kast.protocol.contract.IdeLifecycleFailure
import io.github.amichne.kast.protocol.contract.IdeLifecycleResult
import io.github.amichne.kast.protocol.wire.CanonicalHostedContract
import java.nio.file.Path
import java.util.UUID
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test

class IdeInstallationManagementTest {
    @Test
    fun `installer can resume an exact prior Host with a different semantic contract`() {
        val inspected = inspected(Path.of("/owned/idea"))
        val command = IdeLifecycleCommand.ResumeHost(inspected.host, "update")
        val expected = IdeLifecycleResult.HostResumed(inspected.host, "update")
        val exchanges = mutableListOf<Pair<Path, IdeLifecycleCommand>>()
        assertEquals(
            expected,
            manageInspectedInstallation(inspected, command) { home, sent ->
                exchanges += home to sent
                expected
            },
        )
        assertEquals(listOf(Path.of(inspected.home) to command), exchanges)
    }

    @Test
    fun `installer rejects a foreign Host without a second exchange`() {
        val inspected = inspected(Path.of("/owned/idea"))
        assertEquals(
            IdeLifecycleResult.Blocked(IdeLifecycleFailure.WRONG_HOST),
            manageInspectedInstallation(inspected, IdeLifecycleCommand.ResumeHost("foreign", "update")) { _, _ ->
                error("A foreign Host must not receive a second exchange")
            },
        )
    }

    @Test
    fun `normal stop support on a prior Host does not authorize an idle-only stop`() {
        val prior =
            inspected(Path.of("/owned/idea")).copy(capabilities = setOf(IdeLifecycleCapabilityName.HOST_NORMAL_STOP))
        val ordinary = IdeLifecycleCommand.StopHost(prior.host, "update")
        val idle = ordinary.copy(requirement = IdeHostStopRequirement.IDLE)
        val expected = IdeLifecycleResult.HostStopRequested(prior.host, "update", checkNotNull(prior.runtimeIdentity))

        assertEquals(expected, manageInspectedInstallation(prior, ordinary) { _, _ -> expected })
        assertEquals(
            IdeLifecycleResult.Blocked(IdeLifecycleFailure.COMPATIBILITY_REJECTED),
            manageInspectedInstallation(prior, idle) { _, _ ->
                error("Prior Host must not receive an idle-only request")
            },
        )

        val policy = requiredHostedCompatibilityPolicy()
        check(policy is Refinement.Refined)
        val current =
            prior.copy(
                compatibility =
                    HostedCompatibilityDocument(
                        policy.value.ideBuild.value,
                        policy.value.kotlinPluginBuild.value,
                        "1.2.3",
                        CanonicalHostedContract.document,
                    )
            )
        assertEquals(
            expected,
            manageInspectedInstallation(current, idle) { _, sent ->
                assertEquals(idle, sent)
                expected
            },
        )
    }

    private fun inspected(idea: Path): IdeLifecycleResult.Inspected {
        val host = UUID(0, 1).toString()
        return IdeLifecycleResult.Inspected(
            host,
            idea.toString(),
            "263.1.1",
            emptyList(),
            HostedCompatibilityDocument(
                "263.1.1",
                "263.1.1-IJ",
                "1.2.3",
                HostedContractDocument(
                    runtimeProtocolIdentity = "different.runtime.v1",
                    operationRegistryDigest = "sha256:" + "a".repeat(64),
                    wireSchemaDigest = "sha256:" + "b".repeat(64),
                    capabilities = listOf("query.run"),
                ),
            ),
            capabilities = setOf(IdeLifecycleCapabilityName.HOST_SETTLEMENT),
            runtimeIdentity =
                IdeHostRuntimeIdentity(
                    idea.toString(),
                    "/profile",
                    42,
                    100,
                    host,
                    IdeHostBuildIdentity("1.2.3", "a".repeat(40), "b".repeat(40)),
                ),
        )
    }
}
