package io.github.amichne.kast.coordinator.ide

import io.github.amichne.kast.distribution.managed.canonicalRootFixture
import io.github.amichne.kast.evidence.read.ReadRootSyntax
import io.github.amichne.kast.evidence.read.fixtures.readTestGeneration
import io.github.amichne.kast.kernel.EvidenceBasis
import io.github.amichne.kast.kernel.EvidenceEnvelope
import io.github.amichne.kast.kernel.LiveReadContentView
import io.github.amichne.kast.kernel.OperationOutcome
import io.github.amichne.kast.kernel.ReadLimits
import io.github.amichne.kast.kernel.Refinement
import io.github.amichne.kast.protocol.contract.BoundedProtocolList
import io.github.amichne.kast.protocol.contract.DiagnosticCheckRequest
import io.github.amichne.kast.protocol.contract.DiagnosticCheckResult
import io.github.amichne.kast.protocol.contract.DiagnosticDocument
import io.github.amichne.kast.protocol.contract.DiagnosticLocationDocument
import io.github.amichne.kast.protocol.contract.DiagnosticRangeDocument
import io.github.amichne.kast.protocol.contract.DiagnosticSeverityDocument
import io.github.amichne.kast.protocol.contract.ProtocolCount
import io.github.amichne.kast.protocol.contract.ProtocolOffset
import io.github.amichne.kast.protocol.contract.ProtocolText
import io.github.amichne.kast.protocol.wire.CanonicalOperationWireBindings
import io.github.amichne.kast.protocol.wire.WireEncoding
import io.github.amichne.kast.protocol.wire.presentation.OperationPreparation
import io.github.amichne.kast.protocol.wire.presentation.ProjectedOperationOutcome
import io.github.amichne.kast.protocol.wire.presentation.canonicalCliRequestPreparers
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.DataInputStream
import java.io.DataOutputStream
import java.nio.file.FileSystems
import java.nio.file.Path
import java.util.UUID
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertInstanceOf
import org.junit.jupiter.api.Test

class HostResponseEvidenceTest {
    @Test
    fun `unrepresentable default frame rejects before reading its body`() {
        val input = framed(Int.MAX_VALUE, byteArrayOf(1))
        val evidence = ArrayList<HostResponseEvidence>()
        val exchange =
            readHostResponse(input, ReadLimits.Default, evidence::add) {
                error("Unrepresentable response reached decoder")
            }
        assertEquals(HostExchange.Rejected(HostFailure.RESPONSE_REJECTED), exchange)
        assertEquals(1, input.available())
        assertEquals(
            listOf(
                HostResponseEvidence.Frame(
                    Int.MAX_VALUE,
                    2_147_483_646,
                    HostResponseFrameOutcome.OVER_LIMIT,
                )
            ),
            evidence,
        )
    }

    @Test
    fun `default framing drains and validates a response larger than the historical cap`() {
        val fixture = ResponseFixture()
        val bytes = fixture.reply() + ByteArray(1_572_864) { 32 }
        val evidence = ArrayList<HostResponseEvidence>()
        val exchange =
            readHostResponse(framed(bytes.size, bytes), ReadLimits.Default, evidence::add) { raw ->
                HostDocuments.responseWithEvidence(
                    raw = raw,
                    root = fixture.root,
                    operation = fixture.operation,
                    descriptor = fixture.descriptor,
                )
            }
        assertInstanceOf(HostExchange.Semantic::class.java, exchange)
        assertEquals(HostResponseBodyOutcome.DRAINED, (evidence[1] as HostResponseEvidence.Body).outcome)
        assertEquals(HostResponseEvidence.Decoded(HostResponseDecodeOutcome.SEMANTIC), evidence.last())
    }

    @Test
    fun `valid semantic response records exact frame body and accepted decoder outcome`() {
        val fixture = ResponseFixture()
        val bytes = fixture.reply()
        val evidence = ArrayList<HostResponseEvidence>()
        val exchange =
            readHostResponse(framed(bytes.size, bytes), hostLimits, evidence::add) { raw ->
                HostDocuments.responseWithEvidence(
                    raw = raw,
                    root = fixture.root,
                    operation = fixture.operation,
                    descriptor = fixture.descriptor,
                )
            }
        assertInstanceOf(HostExchange.Semantic::class.java, exchange)
        assertEquals(
            listOf(
                HostResponseEvidence.Frame(bytes.size, 65536, HostResponseFrameOutcome.ADMITTED),
                HostResponseEvidence.Body(bytes.size, bytes.size, HostResponseBodyOutcome.DRAINED),
                HostResponseEvidence.Decoded(HostResponseDecodeOutcome.SEMANTIC),
            ),
            evidence,
        )
    }

    @Test
    fun `an admitted response presents workspace files relative to the admitted root`() {
        val fixture = ResponseFixture()
        val files = listOf("/workspace/src/Main.kt", "/workspace-other/Main.kt")
        val decoded = fixture.decode(fixture.reply(files = files).decodeToString())
        val outcome = (decoded.exchange as HostExchange.Semantic).outcome as ProjectedOperationOutcome.Complete
        val document = Json.parseToJsonElement(outcome.document.value).jsonObject
        val locations = document.getValue("diagnostics").jsonArray.map { it.jsonObject.getValue("location").jsonObject }
        assertEquals(
            listOf("src/Main.kt", "/workspace-other/Main.kt"),
            locations.map { it.getValue("file").jsonPrimitive.content },
        )
        val live = document.getValue("live").jsonObject
        assertEquals("/workspace", live.getValue("root").jsonPrimitive.content)
    }

    @Test
    fun `oversize frame records rejection before reading body or invoking decoder`() {
        val evidence = ArrayList<HostResponseEvidence>()
        var decodes = 0
        val input = framed(65537, byteArrayOf(1, 2, 3))
        val exchange =
            readHostResponse(input, hostLimits, evidence::add) {
                decodes++
                error("Oversize response reached decoder")
            }
        assertEquals(HostExchange.Rejected(HostFailure.RESPONSE_REJECTED), exchange)
        assertEquals(0, decodes)
        assertEquals(3, input.available())
        assertEquals(
            listOf(HostResponseEvidence.Frame(65537, 65536, HostResponseFrameOutcome.OVER_LIMIT)),
            evidence,
        )
    }

    @Test
    fun `truncated body records exact drained bytes and cannot reach decoder`() {
        val evidence = ArrayList<HostResponseEvidence>()
        var decodes = 0
        val exchange =
            readHostResponse(framed(3, byteArrayOf(1)), hostLimits, evidence::add) {
                decodes++
                error("Truncated response reached decoder")
            }
        assertEquals(HostExchange.Rejected(HostFailure.RESPONSE_REJECTED), exchange)
        assertEquals(0, decodes)
        assertEquals(
            listOf(
                HostResponseEvidence.Frame(3, 65536, HostResponseFrameOutcome.ADMITTED),
                HostResponseEvidence.Body(3, 1, HostResponseBodyOutcome.TRUNCATED),
            ),
            evidence,
        )
    }

    @Test
    fun `malformed JSON and malformed canonical envelope retain different causes`() {
        val fixture = ResponseFixture()
        val invalidJson = fixture.decode("{")
        val invalidEnvelope =
            fixture.decode(checkNotNull(javaClass.getResource("/host-response/invalid-envelope.json")).readText())
        assertEquals(HostExchange.Rejected(HostFailure.RESPONSE_REJECTED), invalidJson.exchange)
        assertEquals(HostExchange.Rejected(HostFailure.RESPONSE_REJECTED), invalidEnvelope.exchange)
        assertEquals(
            HostResponseEvidence.Rejected(
                HostResponseStage.STRICT_JSON,
                HostFailure.RESPONSE_REJECTED,
                HostResponseCause.StrictJson,
            ),
            invalidJson.evidence,
        )
        assertEquals(
            HostResponseEvidence.Rejected(
                HostResponseStage.CANONICAL_WIRE,
                HostFailure.RESPONSE_REJECTED,
                HostResponseCause.MalformedEnvelope,
            ),
            invalidEnvelope.evidence,
        )
    }

    @Test
    fun `foreign live host remains a finite basis rejection after canonical decoding`() {
        val fixture = ResponseFixture()
        val rejected =
            fixture.decode(fixture.reply(UUID.fromString("00000000-0000-0000-0000-000000000002")).decodeToString())
        assertEquals(HostExchange.Rejected(HostFailure.RESPONSE_REJECTED), rejected.exchange)
        assertEquals(
            HostResponseEvidence.Rejected(
                HostResponseStage.LIVE_BASIS,
                HostFailure.RESPONSE_REJECTED,
                HostResponseCause.Basis(HostResponseBasisFailure.HOST_MISMATCH),
            ),
            rejected.evidence,
        )
    }

    @Test
    fun `nonpositive frame remains finite and does not invoke decoder`() {
        val evidence = ArrayList<HostResponseEvidence>()
        val exchange =
            readHostResponse(framed(0, byteArrayOf()), hostLimits, evidence::add) {
                error("Nonpositive response reached decoder")
            }
        assertEquals(HostExchange.Rejected(HostFailure.RESPONSE_REJECTED), exchange)
        assertEquals(
            listOf(HostResponseEvidence.Frame(0, 65536, HostResponseFrameOutcome.NONPOSITIVE)),
            evidence,
        )
    }

    @Test
    fun `published canonical evidence retains the precise private basis cause`() {
        val fixture = ResponseFixture()
        val published = EvidenceBasis.Published((readTestGeneration(7) as Refinement.Refined).value)
        val rejected = fixture.decode(fixture.replyWithBasis(published).decodeToString())
        assertEquals(HostExchange.Rejected(HostFailure.RESPONSE_REJECTED), rejected.exchange)
        assertEquals(
            HostResponseEvidence.Rejected(
                HostResponseStage.LIVE_BASIS,
                HostFailure.RESPONSE_REJECTED,
                HostResponseCause.Basis(HostResponseBasisFailure.PUBLISHED),
            ),
            rejected.evidence,
        )
    }

    @Test
    fun `foreign canonical root retains the precise private basis cause`() {
        val fixture = ResponseFixture()
        val rejected = fixture.decode(fixture.reply(path = "/other").decodeToString())
        assertEquals(HostExchange.Rejected(HostFailure.RESPONSE_REJECTED), rejected.exchange)
        assertEquals(
            HostResponseEvidence.Rejected(
                HostResponseStage.LIVE_BASIS,
                HostFailure.RESPONSE_REJECTED,
                HostResponseCause.Basis(HostResponseBasisFailure.ROOT_MISMATCH),
            ),
            rejected.evidence,
        )
    }

    private fun framed(announced: Int, bytes: ByteArray): DataInputStream {
        val output = ByteArrayOutputStream()
        DataOutputStream(output).use { stream ->
            stream.writeInt(announced)
            stream.write(bytes)
        }
        return DataInputStream(ByteArrayInputStream(output.toByteArray()))
    }

    private val hostLimits =
        (ReadLimits.resolve(mapOf("KAST_READ_HOST_RESPONSE_BYTES" to "65536")) as Refinement.Refined).value
}

private class ResponseFixture {
    val root = canonicalRootFixture(Path.of("/workspace"))
    val descriptor =
        HostDescriptor(
            refined(HostedEndpointOwnerPid.parse("123")),
            UUID.fromString("00000000-0000-0000-0000-000000000001"),
        )
    val operation: HostOperation.Read =
        refined(
            HostOperation.Read.admit(
                (canonicalCliRequestPreparers()
                        .diagnosticCheck
                        .prepare(
                            DiagnosticCheckRequest(
                                refined(ProtocolText.parse("src")),
                                refined(ProtocolCount.parse(10)),
                            )
                        ) as OperationPreparation.Prepared)
                    .request
            )
        )

    fun reply(
        host: UUID = descriptor.host,
        path: String = root.path.toString(),
        files: List<String> = emptyList(),
    ): ByteArray {
        val basis =
            EvidenceBasis.Live(
                refined(
                    ReadRootSyntax(FileSystems.getDefault())
                        .decode(
                            workspaceRoot = path,
                            host = host,
                            epoch = 7,
                            contentView = LiveReadContentView.SAVED_PSI_COMMITTED,
                            version = 1,
                        )
                )
            )
        return replyWithBasis(basis, files)
    }

    private fun diagnostic(file: String): DiagnosticDocument {
        val offset = refined(ProtocolOffset.parse(0))
        return DiagnosticDocument(
            DiagnosticSeverityDocument.WARNING,
            refined(ProtocolText.parse("UNUSED")),
            refined(ProtocolText.parse("unused")),
            DiagnosticLocationDocument(
                refined(ProtocolText.parse("candidate")),
                refined(ProtocolText.parse(file)),
                refined(DiagnosticRangeDocument.create(offset, offset)),
            ),
        )
    }

    fun replyWithBasis(basis: EvidenceBasis, files: List<String> = emptyList()): ByteArray {
        val binding = CanonicalOperationWireBindings.diagnosticCheck
        val result = DiagnosticCheckResult(refined(BoundedProtocolList.create(files.map(::diagnostic))))
        return (binding.encodeOutcome(OperationOutcome.Complete(EvidenceEnvelope(binding.operation.id, basis, result)))
                as WireEncoding.Encoded)
            .document
            .toByteArray()
    }

    fun decode(raw: String): HostDecodedResponse =
        HostDocuments.responseWithEvidence(
            raw = raw.toByteArray(),
            root = root,
            operation = operation,
            descriptor = descriptor,
        )

    private fun <Value, Failure> refined(value: Refinement<Value, Failure>): Value = (value as Refinement.Refined).value
}
