package io.github.amichne.kast.cli.ide

import io.github.amichne.kast.cli.*
import io.github.amichne.kast.coordinator.DaemonCanonicalRead
import io.github.amichne.kast.coordinator.DaemonOperationCall
import io.github.amichne.kast.coordinator.DaemonOperationClient
import io.github.amichne.kast.coordinator.DaemonOperationClientRejection
import io.github.amichne.kast.coordinator.DaemonOperationFailure
import io.github.amichne.kast.coordinator.DaemonOperationResult
import io.github.amichne.kast.coordinator.ide.HostDescriptor
import io.github.amichne.kast.coordinator.ide.HostDocuments
import io.github.amichne.kast.coordinator.ide.HostExchange
import io.github.amichne.kast.coordinator.ide.HostFailure
import io.github.amichne.kast.coordinator.ide.HostOperation
import io.github.amichne.kast.coordinator.ide.HostReadOperation
import io.github.amichne.kast.coordinator.ide.HostedEndpointOwnerPid
import io.github.amichne.kast.coordinator.query.PublicToolContract
import io.github.amichne.kast.distribution.managed.CanonicalRootDiscoverer
import io.github.amichne.kast.distribution.managed.CanonicalRootDiscovery
import io.github.amichne.kast.distribution.managed.canonicalRootFixture
import io.github.amichne.kast.kernel.*
import io.github.amichne.kast.kernel.Refinement
import io.github.amichne.kast.protocol.contract.*
import io.github.amichne.kast.protocol.wire.*
import io.github.amichne.kast.protocol.wire.presentation.HostedRequestEffect
import io.github.amichne.kast.protocol.wire.presentation.preparedOperationFixture
import java.nio.file.Path
import java.util.UUID
import kotlinx.serialization.json.*
import org.junit.jupiter.api.Assertions.*
import org.junit.jupiter.api.Test

class HostSemanticReadTest {
    @Test
    fun `direct transport retains admitted tool identity and request instance`() {
        val raw = Json.parseToJsonElement(PublicQueryInputFixture.all(fields = emptyList()))
        val admitted =
            (PublicToolContract.admit(
                    io.github.amichne.kast.protocol.registry.PublicToolIdentity.QUERY_SYMBOLS,
                    raw,
                ) as Refinement.Refined)
                .value
        var calls = 0
        val result =
            executeAdmittedPublicTool(
                admitted,
                root.path,
                HostCliCapabilities(
                    CanonicalRootDiscoverer { CanonicalRootDiscovery.Discovered(root) },
                    DaemonOperationClient { admittedRoot, call ->
                        assertSame(root, admittedRoot)
                        assertSame(admitted, (call as DaemonOperationCall.PublicTool).tool)
                        calls++
                        DaemonOperationResult.Rejected(
                            DaemonOperationClientRejection.Server(
                                DaemonOperationFailure.Host(HostFailure.HOST_UNAVAILABLE)
                            )
                        )
                    },
                ),
            )
        assertEquals(1, calls)
        assertTrue(result is CliExit.BoundaryRejected)
    }

    private val root = canonicalRootFixture(Path.of("/workspace"))
    private val descriptor =
        HostDescriptor(
            (HostedEndpointOwnerPid.parse("123") as Refinement.Refined).value,
            UUID.fromString("00000000-0000-0000-0000-000000000001"),
        )

    @Test
    fun `a canonical read reaches the daemon with its exact request`() {
        val read: DaemonCanonicalRead =
            DaemonCanonicalRead.SourceRead(
                SourceReadRequest(
                    SourceReadAnchorDocument.Symbol(
                        text("exact:v2:e30:44136fa355b3678a1146ad16f7e8649e94fb4fc21fe77e8310c060f61caaff8a")
                    ),
                    SourceRegionSelectionDocument.Anchor,
                    SourceEntitySelectionDocument.None,
                    SourceTextRequestDocument.Complete,
                )
            )
        var calls = 0
        val result =
            executeCanonicalRead(
                read,
                root.path,
                HostCliCapabilities(
                    CanonicalRootDiscoverer { CanonicalRootDiscovery.Discovered(root) },
                    DaemonOperationClient { admittedRoot, call ->
                        assertSame(root, admittedRoot)
                        assertSame(read, (call as DaemonOperationCall.Canonical).read)
                        calls++
                        DaemonOperationResult.Rejected(
                            DaemonOperationClientRejection.Server(
                                DaemonOperationFailure.Host(HostFailure.HOST_UNAVAILABLE)
                            )
                        )
                    },
                ),
            )
        assertEquals(1, calls)
        assertTrue(result.document.value.contains("DAEMON_OPERATION_HOST_HOST_UNAVAILABLE"))
    }

    @Test
    fun `operations outside the hosted read set are unsupported`() {
        for (operation in
            CanonicalOperation.entries.filter { candidate ->
                HostReadOperation.entries.none { it.canonical == candidate }
            }) assertEquals(
            Refinement.Rejected(HostFailure.OPERATION_UNSUPPORTED),
            HostReadOperation.admit(operation),
        )
    }

    @Test
    fun `pre-authority hosted rejection preserves its reason for all read operations`() {
        val rejection =
            """{"schemaVersion":1,"outcome":"rejected","failure":"DIRTY_DOCUMENTS","detail":"saved content required","stage":"EPOCH_OBSERVATION"}"""
        for (kind in HostReadOperation.entries) {
            val operation =
                HostOperation.Read.admit(
                        preparedOperationFixture(
                            kind.canonical,
                            HostedRequestEffect.Operation(kind.canonical),
                            "{}",
                        ) {
                            fail("Rejection projected as semantic success")
                        }
                    )
                    .refined()
            val answer = HostDocuments.response(rejection.toByteArray(), root, operation, descriptor)
            assertTrue(answer is HostExchange.HostRejected, kind.name)
            assertEquals(rejection, (answer as HostExchange.HostRejected).document.value, kind.name)
            assertTrue(
                HostDocuments.response(
                    rejection.replace("DIRTY_DOCUMENTS", "UNKNOWN").toByteArray(),
                    root,
                    operation,
                    descriptor,
                ) is HostExchange.Rejected
            )
        }
    }

    private fun text(value: String) = ProtocolText.parse(value).refined()

    private fun <T, F> Refinement<T, F>.refined(): T = (this as Refinement.Refined).value
}
