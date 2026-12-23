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
import io.github.amichne.kast.coordinator.ide.admitOutcome
import io.github.amichne.kast.coordinator.query.PublicToolContract
import io.github.amichne.kast.distribution.managed.CanonicalRootDiscoverer
import io.github.amichne.kast.distribution.managed.CanonicalRootDiscovery
import io.github.amichne.kast.distribution.managed.canonicalRootFixture
import io.github.amichne.kast.evidence.read.ReadRootSyntax
import io.github.amichne.kast.evidence.read.fixtures.readTestGeneration
import io.github.amichne.kast.kernel.*
import io.github.amichne.kast.kernel.Refinement
import io.github.amichne.kast.protocol.contract.*
import io.github.amichne.kast.protocol.wire.*
import io.github.amichne.kast.protocol.wire.presentation.HostedRequestEffect
import io.github.amichne.kast.protocol.wire.presentation.preparedOperationFixture
import java.nio.file.FileSystems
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
    private val live = liveBasis(descriptor.host, 7)
    private val published = EvidenceBasis.Published(readTestGeneration(7).refined())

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
    fun `each successful read binding requires the original live host and rejects published evidence`() {
        val replies: List<Pair<HostReadOperation, (EvidenceBasis) -> String>> =
            listOf(
                HostReadOperation.QUERY_RUN to
                    { basis ->
                        encoded(
                            CanonicalOperationWireBindings.queryRun,
                            QueryRunResult(fixtureQueryQuestion(), empty(), empty()),
                            basis,
                        )
                    },
                HostReadOperation.DIAGNOSTIC_CHECK to
                    { basis ->
                        encoded(CanonicalOperationWireBindings.diagnosticCheck, DiagnosticCheckResult(empty()), basis)
                    },
            )
        for ((operation, encode) in replies) {
            assertEquals(
                Refinement.Refined(Unit),
                operation.admitOutcome(encode(live), root, descriptor),
                operation.name,
            )
            assertEquals(
                Refinement.Rejected(HostFailure.RESPONSE_REJECTED),
                operation.admitOutcome(encode(published), root, descriptor),
                operation.name,
            )
            assertEquals(
                Refinement.Rejected(HostFailure.RESPONSE_REJECTED),
                operation.admitOutcome(
                    encode(live),
                    root,
                    HostDescriptor(
                        (HostedEndpointOwnerPid.parse("123") as Refinement.Refined).value,
                        UUID.fromString("00000000-0000-0000-0000-000000000002"),
                    ),
                ),
                operation.name,
            )
        }
        val query = replies.first().second(live)
        for (operation in HostReadOperation.entries.filter { it != HostReadOperation.QUERY_RUN }) {
            assertEquals(
                Refinement.Rejected(HostFailure.RESPONSE_REJECTED),
                operation.admitOutcome(query, root, descriptor),
            )
        }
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

    @Test
    fun `source host admission rejects foreign moved and published nested evidence`() {
        val binding = CanonicalOperationWireBindings.sourceRead
        val document = Json.parseToJsonElement(encoded(binding, sourceResult(live), live)).jsonObject
        assertEquals(
            Refinement.Refined(Unit),
            HostReadOperation.SOURCE_READ.admitOutcome(document.toString(), root, descriptor),
        )
        val foreign = liveBasis(UUID.fromString("00000000-0000-0000-0000-000000000002"), 7)
        val moved = liveBasis(descriptor.host, 8)
        for (basis in listOf(published, foreign, moved)) {
            val nested =
                Json.parseToJsonElement(encoded(binding, sourceResult(basis), basis))
                    .jsonObject
                    .getValue("body")
                    .jsonObject
                    .getValue("result")
                    .jsonObject
                    .getValue("snapshot")
            val body = document.getValue("body").jsonObject
            val result = body.getValue("result").jsonObject
            val conflicting =
                JsonObject(
                    document + ("body" to JsonObject(body + ("result" to JsonObject(result + ("snapshot" to nested)))))
                )
            assertEquals(
                Refinement.Rejected(HostFailure.RESPONSE_REJECTED),
                HostReadOperation.SOURCE_READ.admitOutcome(conflicting.toString(), root, descriptor),
            )
        }
    }

    private fun liveBasis(host: UUID, epoch: Long) =
        EvidenceBasis.Live(
            ReadRootSyntax(FileSystems.getDefault())
                .decode(root.path.toString(), host, epoch, LiveReadContentView.SAVED_PSI_COMMITTED, 1)
                .refined()
        )

    private fun sourceResult(basis: EvidenceBasis): SourceReadResult {
        val snapshot =
            SourceSnapshotDocument(
                text("/workspace"),
                when (basis) {
                    is EvidenceBasis.Published ->
                        SourceSnapshotContextDocument.Published(basis.generation, text("source-state"))
                    is EvidenceBasis.Live -> SourceSnapshotContextDocument.Live(basis.evidence)
                },
                text("src/Empty.kt"),
                text("text-digest"),
                SourceCoordinateUnitDocument.UTF16_CODE_UNIT,
                SourceLengthDocument.parse(0).refined(),
            )
        val zero = ProtocolOffset.parse(0).refined()
        val selection =
            SourceSelectionDocument(
                text("source-selector-v1:fixture"),
                SourceSelectionRangeDocument.create(zero, zero).refined(),
            )
        return SourceReadResult(
            snapshot,
            SourceRegionDocument(SourceRegionKindDocument.FILE, selection),
            empty(),
            SourceTextProjectionDocument.NotRequested,
        )
    }

    private fun <R : OperationResult, Q : OperationQualification, F : OperationRejection> encoded(
        binding: OperationWireBinding<*, R, Q, F>,
        result: R,
        basis: EvidenceBasis,
    ): String =
        (binding.encodeOutcome(OperationOutcome.Complete(EvidenceEnvelope(binding.operation.id, basis, result)))
                as WireEncoding.Encoded)
            .document

    private fun text(value: String) = ProtocolText.parse(value).refined()

    private fun <T> empty(): BoundedProtocolList<T> = BoundedProtocolList.create(emptyList<T>()).refined()

    private fun <T, F> Refinement<T, F>.refined(): T = (this as Refinement.Refined).value
}

private fun fixtureQueryQuestion(): io.github.amichne.kast.protocol.contract.QueryQuestionDocument {
    fun <Value, Failure> fixtureValue(value: io.github.amichne.kast.kernel.Refinement<Value, Failure>): Value =
        when (value) {
            is io.github.amichne.kast.kernel.Refinement.Refined -> value.value
            is io.github.amichne.kast.kernel.Refinement.Rejected -> error("Invalid question fixture: ${value.failure}")
        }
    return io.github.amichne.kast.protocol.contract.QueryQuestionDocument(
        io.github.amichne.kast.protocol.contract.QueryFromDocument.Location(
            fixtureValue(io.github.amichne.kast.protocol.contract.ProtocolText.parse("Fixture.kt")),
            fixtureValue(io.github.amichne.kast.protocol.contract.ProtocolOffset.parse(0)),
        ),
        fixtureValue(io.github.amichne.kast.protocol.contract.BoundedProtocolList.create(emptyList())),
        io.github.amichne.kast.protocol.contract.QueryOutputDocument.Symbols(
            fixtureValue(
                io.github.amichne.kast.protocol.contract.BoundedProtocolList.create(
                    listOf(io.github.amichne.kast.protocol.contract.QuerySymbolFieldDocument.NAME)
                )
            )
        ),
    )
}
