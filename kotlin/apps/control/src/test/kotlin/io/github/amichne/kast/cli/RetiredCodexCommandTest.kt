package io.github.amichne.kast.cli

import io.github.amichne.kast.appserver.AppServerAction
import io.github.amichne.kast.appserver.AppServerManager
import io.github.amichne.kast.cli.command.CliCommandGraphConstruction
import io.github.amichne.kast.cli.command.CliCommandGraphFactory
import io.github.amichne.kast.cli.projection.CliLocalMetadata
import io.github.amichne.kast.cli.projection.CliLocalMetadataAdmission
import io.github.amichne.kast.distribution.managed.CanonicalRootDiscoverer
import io.github.amichne.kast.protocol.wire.presentation.canonicalCliRequestPreparers
import java.nio.file.Path
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class RetiredCodexCommandTest {
    @Test
    fun `retired Codex client commands are absent from the public graph`() {
        val cli = testCli()

        assertTrue(cli.execute(listOf("codex"), Path.of("/missing")) is CliExit.BoundaryRejected)
        assertTrue(cli.execute(listOf("codex", "desktop"), Path.of("/missing")) is CliExit.BoundaryRejected)
    }

    @Test
    fun `app-server help keeps the broker log locations`() {
        val appServer = testCli().execute(listOf("app-server", "--help"), Path.of("/missing")) as CliExit.Complete
        assertTrue(appServer.document.value.contains("state/broker/<installation-id>/service.log"))
        assertTrue(appServer.document.value.contains("state/broker/<installation-id>/launch-environment"))
        assertTrue(appServer.document.value.contains("KAST_DEBUG=1"))
    }

    @Test
    fun `destructive App Server recovery is absent from the public graph`() {
        val actions = mutableListOf<AppServerAction>()
        val manager = AppServerManager { action, _ ->
            actions.add(action)
            error("retired recovery reached the manager")
        }
        val cli = testCli(manager)

        assertTrue(cli.execute(listOf("app-server", "repair"), Path.of("/missing")) is CliExit.BoundaryRejected)
        assertEquals(emptyList<AppServerAction>(), actions)
        assertTrue(
            cli.execute(listOf("app-server", "repair", "--destructive"), Path.of("/missing"))
                is CliExit.BoundaryRejected
        )
        assertEquals(emptyList<AppServerAction>(), actions)
    }

    @Test
    fun `retired service commands reject before reaching the manager`() {
        var calls = 0
        val manager = AppServerManager { _, _ ->
            calls++
            error("retired setup command reached the manager")
        }
        val cli = testCli(manager)
        for (command in listOf("bootstrap", "register", "enable", "disable", "stop")) {
            assertTrue(cli.execute(listOf("app-server", command), Path.of("/workspace")) is CliExit.BoundaryRejected)
        }
        for (operation in listOf("claim", "release")) {
            assertTrue(
                cli.execute(listOf("app-server", "control", operation, "thread", "connection"), Path.of("/workspace"))
                    is CliExit.BoundaryRejected
            )
        }
        assertEquals(0, calls)
    }

    private fun testCli(
        appServerManager: AppServerManager = io.github.amichne.kast.appserver.UnavailableAppServerManager
    ): KastCli =
        KastCli(
            commandGraphFactory = commandGraphFactory(),
            rootDiscovery = CanonicalRootDiscoverer { error("command must not discover a root") },
            localMetadata =
                when (val admitted = CliLocalMetadata.admit("1.2.3", "{\"schemaVersion\":1}")) {
                    is CliLocalMetadataAdmission.Admitted -> admitted.metadata
                    is CliLocalMetadataAdmission.Rejected -> error(admitted.failure)
                },
            appServerManager = appServerManager,
            productVersion =
                (io.github.amichne.kast.protocol.contract.KastPluginVersion.parse("1.2.3")
                        as io.github.amichne.kast.kernel.Refinement.Refined)
                    .value,
        )

    private fun commandGraphFactory(): CliCommandGraphFactory =
        when (val construction = CliCommandGraphFactory.create(canonicalCliRequestPreparers())) {
            is CliCommandGraphConstruction.Created -> construction.factory
            is CliCommandGraphConstruction.Rejected -> error(construction.failures)
        }
}
