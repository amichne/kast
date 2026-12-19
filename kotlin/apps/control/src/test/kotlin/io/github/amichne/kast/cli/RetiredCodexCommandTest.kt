package io.github.amichne.kast.cli

import io.github.amichne.kast.cli.command.CliCommandGraphConstruction
import io.github.amichne.kast.cli.command.CliCommandGraphFactory
import io.github.amichne.kast.cli.projection.CliLocalMetadata
import io.github.amichne.kast.cli.projection.CliLocalMetadataAdmission
import io.github.amichne.kast.distribution.managed.CanonicalRootDiscoverer
import io.github.amichne.kast.protocol.wire.presentation.canonicalCliRequestPreparers
import java.nio.file.Path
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
    fun `retired App Server commands are absent from the public graph`() {
        val cli = testCli()
        for (command in listOf("status", "bootstrap", "register", "enable", "disable", "stop", "repair")) {
            assertTrue(cli.execute(listOf("app-server", command), Path.of("/workspace")) is CliExit.BoundaryRejected)
        }
        assertTrue(cli.execute(listOf("app-server"), Path.of("/workspace")) is CliExit.BoundaryRejected)
    }

    private fun testCli(): KastCli =
        KastCli(
            commandGraphFactory = commandGraphFactory(),
            rootDiscovery = CanonicalRootDiscoverer { error("command must not discover a root") },
            localMetadata =
                when (val admitted = CliLocalMetadata.admit("1.2.3", "{\"schema_version\":1}")) {
                    is CliLocalMetadataAdmission.Admitted -> admitted.metadata
                    is CliLocalMetadataAdmission.Rejected -> error(admitted.failure)
                },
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
