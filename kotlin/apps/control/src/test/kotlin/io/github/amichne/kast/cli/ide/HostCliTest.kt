package io.github.amichne.kast.cli.ide

import io.github.amichne.kast.coordinator.ide.HostDescriptor
import io.github.amichne.kast.coordinator.ide.HostDocuments
import io.github.amichne.kast.coordinator.ide.HostExchange
import io.github.amichne.kast.coordinator.ide.HostFailure
import io.github.amichne.kast.coordinator.ide.HostOperation
import io.github.amichne.kast.coordinator.ide.HostSocketClient
import io.github.amichne.kast.coordinator.ide.HostedEndpointOwnerPid
import io.github.amichne.kast.coordinator.ide.admitLiveEvidence
import io.github.amichne.kast.distribution.managed.canonicalRootFixture
import io.github.amichne.kast.evidence.read.ReadRootSyntax
import io.github.amichne.kast.evidence.read.fixtures.readTestGeneration
import io.github.amichne.kast.kernel.Refinement
import java.nio.file.FileSystems
import java.nio.file.Files
import java.nio.file.Path
import org.junit.jupiter.api.Assertions.*
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir

class HostCliTest {
    @TempDir lateinit var temporary: Path
    private val root = canonicalRootFixture(Path.of("/workspace"))
    private val host = java.util.UUID.fromString("00000000-0000-0000-0000-000000000001")
    private val descriptor = HostDescriptor((HostedEndpointOwnerPid.parse("123") as Refinement.Refined).value, host)

    @Test
    fun `query response evidence must belong to the admitted live host and root`() {
        fun live(path: String, nonce: java.util.UUID) =
            io.github.amichne.kast.kernel.EvidenceBasis.Live(
                (ReadRootSyntax(FileSystems.getDefault())
                        .decode(
                            path,
                            nonce,
                            1,
                            io.github.amichne.kast.kernel.LiveReadContentView.SAVED_PSI_COMMITTED,
                            1,
                        ) as Refinement.Refined)
                    .value
            )
        assertEquals(Refinement.Refined(Unit), admitLiveEvidence(live("/workspace", host), root, descriptor))
        for (basis in
            listOf(
                live("/other", host),
                live("/workspace", java.util.UUID.fromString("00000000-0000-0000-0000-000000000002")),
                io.github.amichne.kast.kernel.EvidenceBasis.Published(
                    (readTestGeneration(1) as Refinement.Refined).value
                ),
            )) assertEquals(
            Refinement.Rejected(HostFailure.RESPONSE_REJECTED),
            admitLiveEvidence(basis, root, descriptor),
        )
    }

    @Test
    fun `missing managed configuration rejects without creating endpoint state`() {
        val result = HostSocketClient(temporary).query(root, HostOperation.Status)
        assertEquals(HostExchange.Rejected(HostFailure.CONFIGURATION_REJECTED), result)
        assertFalse(Files.exists(temporary.resolve(".kast")))
    }

    @Test
    fun `status binds the descriptor host identity and rejects unknown capabilities`() {
        val valid = HostedDescriptorFixture.status("/workspace", host)
        assertTrue(
            HostDocuments.response(valid.toByteArray(), root, HostOperation.Status, descriptor) is HostExchange.Received
        )
        for (invalid in
            listOf(
                valid.replace("123", "124"),
                valid.replace("SOURCE_READ", "IMPORT"),
                valid.replace("KAST_IDE_HOST", "KAST_IDE_ENDPOINT"),
            )) {
            assertTrue(
                HostDocuments.response(invalid.toByteArray(), root, HostOperation.Status, descriptor)
                    is HostExchange.Rejected
            )
        }
    }
}
