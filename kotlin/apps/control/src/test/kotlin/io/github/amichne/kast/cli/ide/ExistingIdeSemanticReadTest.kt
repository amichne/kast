package io.github.amichne.kast.cli.ide

import io.github.amichne.kast.appserver.DaemonCanonicalRead
import io.github.amichne.kast.appserver.DaemonOperationCall
import io.github.amichne.kast.appserver.DaemonOperationClient
import io.github.amichne.kast.appserver.DaemonOperationClientRejection
import io.github.amichne.kast.appserver.DaemonOperationFailure
import io.github.amichne.kast.appserver.DaemonOperationResult
import io.github.amichne.kast.appserver.ide.ExistingIdeClient
import io.github.amichne.kast.appserver.ide.ExistingIdeDescriptor
import io.github.amichne.kast.appserver.ide.ExistingIdeDocuments
import io.github.amichne.kast.appserver.ide.ExistingIdeExchange
import io.github.amichne.kast.appserver.ide.ExistingIdeFailure
import io.github.amichne.kast.appserver.ide.ExistingIdeOperation
import io.github.amichne.kast.appserver.ide.ExistingIdeReadOperation
import io.github.amichne.kast.appserver.ide.HostedEndpointOwnerPid
import io.github.amichne.kast.appserver.ide.admitOutcome
import io.github.amichne.kast.appserver.query.PublicToolContract
import io.github.amichne.kast.cli.*
import io.github.amichne.kast.cli.command.CliAction
import io.github.amichne.kast.cli.command.CliRequestDocumentInput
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
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.*
import org.junit.jupiter.api.Assertions.*
import org.junit.jupiter.api.Test

class ExistingIdeSemanticReadTest {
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
                ExistingIdeCliCapabilities(
                    CanonicalRootDiscoverer { CanonicalRootDiscovery.Discovered(root) },
                    ExistingIdeClient { _, _ -> fail("Unexpected direct IDE call") },
                    DaemonOperationClient { admittedRoot, call ->
                        assertSame(root, admittedRoot)
                        assertSame(admitted, (call as DaemonOperationCall.PublicTool).tool)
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
        assertTrue(result is CliExit.BoundaryRejected)
    }

    private val root = canonicalRootFixture(Path.of("/workspace"))
    private val descriptor =
        ExistingIdeDescriptor(
            (HostedEndpointOwnerPid.parse("123") as Refinement.Refined).value,
            UUID.fromString("00000000-0000-0000-0000-000000000001"),
        )
    private val live = liveBasis(descriptor.host, 7)
    private val published = EvidenceBasis.Published(readTestGeneration(7).refined())
    private val requests =
        listOf(
            Triple(
                "tool query_symbols",
                ExistingIdeReadOperation.QUERY_RUN,
                PublicQueryInputFixture.all(fields = emptyList()),
            ),
            Triple(
                "source read",
                ExistingIdeReadOperation.SOURCE_READ,
                Json {
                        encodeDefaults = true
                        classDiscriminator = "type"
                    }
                    .encodeToString(
                        SourceReadRequest.serializer(),
                        SourceReadRequest(
                            SourceReadAnchorDocument.Symbol(
                                text("exact:v2:e30:44136fa355b3678a1146ad16f7e8649e94fb4fc21fe77e8310c060f61caaff8a")
                            ),
                            SourceRegionSelectionDocument.Anchor,
                            SourceEntitySelectionDocument.None,
                            SourceTextRequestDocument.Complete,
                            SourceEntityLimitDocument.parse(10).refined(),
                            SourceTextByteLimitDocument.parse(4096).refined(),
                        ),
                    ),
            ),
            Triple(
                "tool check_diagnostics",
                ExistingIdeReadOperation.DIAGNOSTIC_CHECK,
                Json.encodeToString(CheckDiagnosticsFixture("src", 10)),
            ),
        )

    @Serializable
    private data class CheckDiagnosticsFixture(
        @SerialName("relative_path") val relativePath: String,
        @SerialName("max_diagnostics") val maxDiagnostics: Int,
    )

    @Test
    fun `all semantic reads use the daemon without direct host fallback`() {
        for ((command, operation, document) in
            requests.flatMap { (command, operation, document) ->
                listOf(Triple(command, operation, document), Triple("-- $command", operation, document))
            }) {
            var calls = 0
            var daemonCalls = 0
            val result =
                executeExistingIdeCli(
                    command.split(' '),
                    root.path,
                    CanonicalRootDiscoverer { CanonicalRootDiscovery.Discovered(root) },
                    ExistingIdeClient { admittedRoot, admitted ->
                        assertSame(root, admittedRoot)
                        assertEquals(operation, (admitted as ExistingIdeOperation.Read).kind)
                        calls++
                        ExistingIdeExchange.Rejected(ExistingIdeFailure.HOST_UNAVAILABLE)
                    },
                    CliRequestDocumentInput.Provided(document),
                    DaemonOperationClient { admittedRoot, call ->
                        assertSame(root, admittedRoot)
                        when (call) {
                            is DaemonOperationCall.PublicTool ->
                                assertEquals(publicIdentity(command), call.tool.identity)
                            is DaemonOperationCall.Canonical -> assertEquals(operation, canonicalKind(call.read))
                            is DaemonOperationCall.Change -> fail("Read command selected a change")
                            DaemonOperationCall.WorkspaceStatus,
                            DaemonOperationCall.PrepareWorkspace -> fail("Read command selected workspace lifecycle")
                        }
                        daemonCalls++
                        DaemonOperationResult.Rejected(
                            DaemonOperationClientRejection.Server(
                                DaemonOperationFailure.Host(ExistingIdeFailure.HOST_UNAVAILABLE)
                            )
                        )
                    },
                )
            assertEquals(0, calls, command)
            assertEquals(1, daemonCalls, command)
            assertTrue(result.document.value.contains("DAEMON_OPERATION_HOST_HOST_UNAVAILABLE"), command)
        }
    }

    private fun canonicalKind(read: DaemonCanonicalRead): ExistingIdeReadOperation =
        when (read) {
            is DaemonCanonicalRead.SourceRead -> ExistingIdeReadOperation.SOURCE_READ
            DaemonCanonicalRead.DeclaredEffectsCheck -> ExistingIdeReadOperation.DECLARED_EFFECTS_CHECK
        }

    private fun publicIdentity(command: String): io.github.amichne.kast.protocol.registry.PublicToolIdentity =
        when {
            command.contains("check_diagnostics") ->
                io.github.amichne.kast.protocol.registry.PublicToolIdentity.CHECK_DIAGNOSTICS
            else -> io.github.amichne.kast.protocol.registry.PublicToolIdentity.QUERY_SYMBOLS
        }

    @Test
    fun `read help and invalid parsing perform no stdin root or host effects`() {
        val roots = CanonicalRootDiscoverer { fail("Unexpected root discovery") }
        val client = ExistingIdeClient { _, _ -> fail("Unexpected host access") }
        for ((command) in requests) {
            val help =
                executeExistingIdeCli(
                    command.split(' ') + "--help",
                    root.path,
                    roots,
                    client,
                    CliRequestDocumentInput.Deferred { fail("Help read stdin") },
                )
            assertEquals(0, help.code, command)
            val invalid =
                executeExistingIdeCli(
                    command.split(' ') + "unexpected",
                    root.path,
                    roots,
                    client,
                    CliRequestDocumentInput.Deferred { fail("Invalid arguments read stdin") },
                )
            assertNotEquals(0, invalid.code, command)
            assertNotEquals(
                0,
                executeExistingIdeCli(
                        command.split(' '),
                        root.path,
                        roots,
                        client,
                        CliRequestDocumentInput.Provided("{}"),
                    )
                    .code,
                command,
            )
        }
        for (operation in
            CanonicalOperation.entries.filter { candidate ->
                ExistingIdeReadOperation.entries.none { it.canonical == candidate }
            }) assertEquals(
            Refinement.Rejected(ExistingIdeFailure.OPERATION_UNSUPPORTED),
            ExistingIdeReadOperation.admit(operation),
        )
    }

    @Test
    fun `each successful read binding requires the original live host and rejects published evidence`() {
        val replies: List<Pair<ExistingIdeReadOperation, (EvidenceBasis) -> String>> =
            listOf(
                ExistingIdeReadOperation.QUERY_RUN to
                    { basis ->
                        encoded(
                            CanonicalOperationWireBindings.queryRun,
                            QueryRunResult(fixtureQueryQuestion(), empty(), empty()),
                            basis,
                        )
                    },
                ExistingIdeReadOperation.DIAGNOSTIC_CHECK to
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
                Refinement.Rejected(ExistingIdeFailure.RESPONSE_REJECTED),
                operation.admitOutcome(encode(published), root, descriptor),
                operation.name,
            )
            assertEquals(
                Refinement.Rejected(ExistingIdeFailure.RESPONSE_REJECTED),
                operation.admitOutcome(
                    encode(live),
                    root,
                    ExistingIdeDescriptor(
                        (HostedEndpointOwnerPid.parse("123") as Refinement.Refined).value,
                        UUID.fromString("00000000-0000-0000-0000-000000000002"),
                    ),
                ),
                operation.name,
            )
        }
        val query = replies.first().second(live)
        for (operation in ExistingIdeReadOperation.entries.filter { it != ExistingIdeReadOperation.QUERY_RUN }) {
            assertEquals(
                Refinement.Rejected(ExistingIdeFailure.RESPONSE_REJECTED),
                operation.admitOutcome(query, root, descriptor),
            )
        }
    }

    @Test
    fun `pre-authority hosted rejection preserves its reason for all read operations`() {
        val rejection =
            """{"schemaVersion":1,"outcome":"rejected","failure":"DIRTY_DOCUMENTS","detail":"saved content required","stage":"EPOCH_OBSERVATION"}"""
        for (kind in ExistingIdeReadOperation.entries) {
            val operation =
                ExistingIdeOperation.Read.admit(
                        preparedOperationFixture(
                            kind.canonical,
                            HostedRequestEffect.Operation(kind.canonical),
                            "{}",
                        ) {
                            fail("Rejection projected as semantic success")
                        }
                    )
                    .refined()
            val answer = ExistingIdeDocuments.response(rejection.toByteArray(), root, operation, descriptor)
            assertTrue(answer is ExistingIdeExchange.HostRejected, kind.name)
            assertTrue((answer as ExistingIdeExchange.HostRejected).document.value.contains("DIRTY_DOCUMENTS"))
            val exit =
                executeExistingIdeAction(
                    CliAction.Local.ExistingIde(
                        operation,
                        io.github.amichne.kast.cli.command.ide.ExistingIdeRootSelection.CurrentDirectory,
                    ),
                    root.path,
                    CanonicalRootDiscoverer { CanonicalRootDiscovery.Discovered(root) },
                    ExistingIdeClient { _, _ -> answer },
                )
            assertTrue(exit is CliExit.OperationRejected, kind.name)
            assertEquals(0, exit.code)
            assertEquals(rejection, exit.document.value)
            assertTrue(
                ExistingIdeDocuments.response(
                    rejection.replace("DIRTY_DOCUMENTS", "UNKNOWN").toByteArray(),
                    root,
                    operation,
                    descriptor,
                ) is ExistingIdeExchange.Rejected
            )
        }
    }

    @Test
    fun `source host admission rejects foreign moved and published nested evidence`() {
        val binding = CanonicalOperationWireBindings.sourceRead
        val document = Json.parseToJsonElement(encoded(binding, sourceResult(live), live)).jsonObject
        assertEquals(
            Refinement.Refined(Unit),
            ExistingIdeReadOperation.SOURCE_READ.admitOutcome(document.toString(), root, descriptor),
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
                Refinement.Rejected(ExistingIdeFailure.RESPONSE_REJECTED),
                ExistingIdeReadOperation.SOURCE_READ.admitOutcome(conflicting.toString(), root, descriptor),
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
