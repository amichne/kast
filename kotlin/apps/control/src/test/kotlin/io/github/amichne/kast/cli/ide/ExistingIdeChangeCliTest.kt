package io.github.amichne.kast.cli.ide

import io.github.amichne.kast.appserver.DaemonChangeAction
import io.github.amichne.kast.appserver.DaemonOperationCall
import io.github.amichne.kast.appserver.DaemonOperationClient
import io.github.amichne.kast.appserver.DaemonOperationClientRejection
import io.github.amichne.kast.appserver.DaemonOperationFailure
import io.github.amichne.kast.appserver.DaemonOperationResult
import io.github.amichne.kast.appserver.ide.ExistingIdeFailure
import io.github.amichne.kast.cli.CliExit
import io.github.amichne.kast.distribution.managed.CanonicalRootDiscoverer
import io.github.amichne.kast.distribution.managed.CanonicalRootDiscovery
import io.github.amichne.kast.distribution.managed.CanonicalRootFailure
import io.github.amichne.kast.distribution.managed.canonicalRootFixture
import io.github.amichne.kast.kernel.Refinement
import io.github.amichne.kast.protocol.contract.ChangeApplyRequest
import io.github.amichne.kast.protocol.contract.ChangeIntentDocument
import io.github.amichne.kast.protocol.contract.ChangePlanRequest
import io.github.amichne.kast.protocol.contract.ChangeRecoverRequest
import io.github.amichne.kast.protocol.contract.ProtocolText
import java.nio.file.Path
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertSame
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class ExistingIdeChangeCliTest {
    private val root = canonicalRootFixture(Path.of("/workspace"))
    private val identity = text("plan:${"a".repeat(64)}")
    private val changes =
        listOf(
            DaemonChangeAction.Plan(
                ChangePlanRequest(
                    ChangeIntentDocument.AddDeclaration(text("exact:opaque_ref"), text("fun added() = Unit"))
                )
            ),
            DaemonChangeAction.Apply(ChangeApplyRequest(identity)),
            DaemonChangeAction.Recover(ChangeRecoverRequest(identity)),
        )

    @Test
    fun `each change phase reaches the daemon once with its exact request`() {
        for (change in changes) {
            var calls = 0
            val result =
                executeChange(
                    change,
                    root.path,
                    ExistingIdeCliCapabilities(
                        CanonicalRootDiscoverer { CanonicalRootDiscovery.Discovered(root) },
                        DaemonOperationClient { admittedRoot, call ->
                            assertSame(root, admittedRoot)
                            assertSame(change, (call as DaemonOperationCall.Change).action)
                            calls++
                            DaemonOperationResult.Rejected(
                                DaemonOperationClientRejection.Server(
                                    DaemonOperationFailure.Host(ExistingIdeFailure.HOST_UNAVAILABLE)
                                )
                            )
                        },
                    ),
                )
            assertEquals(1, calls)
            assertTrue(result.document.value.contains("DAEMON_OPERATION_HOST_HOST_UNAVAILABLE"))
        }
    }

    @Test
    fun `a rejected root stops every change phase before the daemon`() {
        for (change in changes) {
            val result =
                executeChange(
                    change,
                    root.path,
                    ExistingIdeCliCapabilities(
                        CanonicalRootDiscoverer {
                            CanonicalRootDiscovery.Rejected(CanonicalRootFailure.ROOT_MARKER_NOT_FOUND)
                        },
                        DaemonOperationClient { _, _ -> error("A change without a root reached the daemon") },
                    ),
                )
            assertTrue(result is CliExit.BoundaryRejected)
            assertTrue(result.document.value.contains("ROOT_MARKER_NOT_FOUND"))
        }
    }

    private fun text(value: String) = (ProtocolText.parse(value) as Refinement.Refined).value
}
