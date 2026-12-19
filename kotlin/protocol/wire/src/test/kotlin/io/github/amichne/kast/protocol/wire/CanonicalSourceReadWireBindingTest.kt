package io.github.amichne.kast.protocol.wire

import io.github.amichne.kast.evidence.read.ReadRootSyntax
import io.github.amichne.kast.evidence.read.fixtures.readTestGeneration
import io.github.amichne.kast.kernel.EvidenceBasis
import io.github.amichne.kast.kernel.EvidenceEnvelope
import io.github.amichne.kast.kernel.LiveReadContentView
import io.github.amichne.kast.kernel.OperationOutcome
import io.github.amichne.kast.kernel.Refinement
import io.github.amichne.kast.protocol.contract.BoundedProtocolList
import io.github.amichne.kast.protocol.contract.ProtocolOffset
import io.github.amichne.kast.protocol.contract.ProtocolSourceText
import io.github.amichne.kast.protocol.contract.ProtocolText
import io.github.amichne.kast.protocol.contract.SourceBodyKindDocument
import io.github.amichne.kast.protocol.contract.SourceContainmentDocument
import io.github.amichne.kast.protocol.contract.SourceCoordinateUnitDocument
import io.github.amichne.kast.protocol.contract.SourceDeclarationKindDocument
import io.github.amichne.kast.protocol.contract.SourceDeclarationVisibilityDocument
import io.github.amichne.kast.protocol.contract.SourceEntityCountDocument
import io.github.amichne.kast.protocol.contract.SourceEntityDocument
import io.github.amichne.kast.protocol.contract.SourceEntityFilterDocument
import io.github.amichne.kast.protocol.contract.SourceEntityLimitDocument
import io.github.amichne.kast.protocol.contract.SourceEntitySelectionDocument
import io.github.amichne.kast.protocol.contract.SourceLengthDocument
import io.github.amichne.kast.protocol.contract.SourceLineRangeDocument
import io.github.amichne.kast.protocol.contract.SourceQualifiedProgressDocument
import io.github.amichne.kast.protocol.contract.SourceReadAnchorDocument
import io.github.amichne.kast.protocol.contract.SourceReadLimitationDocument
import io.github.amichne.kast.protocol.contract.SourceReadPageDocument
import io.github.amichne.kast.protocol.contract.SourceReadQualification
import io.github.amichne.kast.protocol.contract.SourceReadRejection
import io.github.amichne.kast.protocol.contract.SourceReadRequest
import io.github.amichne.kast.protocol.contract.SourceReadResult
import io.github.amichne.kast.protocol.contract.SourceRegionDocument
import io.github.amichne.kast.protocol.contract.SourceRegionKindDocument
import io.github.amichne.kast.protocol.contract.SourceRegionSelectionDocument
import io.github.amichne.kast.protocol.contract.SourceSelectionDocument
import io.github.amichne.kast.protocol.contract.SourceSelectionRangeDocument
import io.github.amichne.kast.protocol.contract.SourceSnapshotContextDocument
import io.github.amichne.kast.protocol.contract.SourceSnapshotDocument
import io.github.amichne.kast.protocol.contract.SourceTerminalReasonDocument
import io.github.amichne.kast.protocol.contract.SourceTextByteLimitDocument
import io.github.amichne.kast.protocol.contract.SourceTextProjectionDocument
import io.github.amichne.kast.protocol.contract.SourceTextRequestDocument
import io.github.amichne.kast.protocol.contract.SourceVisibilitySelectionDocument
import java.nio.charset.StandardCharsets
import java.nio.file.FileSystems
import java.security.MessageDigest
import java.util.Base64
import java.util.UUID
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test

class CanonicalSourceReadWireBindingTest {
    @Test
    fun `source read wire retains default limits and first page for installed hosts`() {
        val request =
            SourceReadRequest(
                anchor = SourceReadAnchorDocument.Symbol(text(exactSelectorToken())),
                region = SourceRegionSelectionDocument.Anchor,
                entities = SourceEntitySelectionDocument.None,
                text = SourceTextRequestDocument.Complete,
            )
        val binding = CanonicalOperationWireBindings.sourceRead
        val encoded = binding.encodeRequest(request).encodedDocument()
        assertEquals(true, encoded.contains("\"entity_limit\":250"))
        assertEquals(true, encoded.contains("\"text_byte_limit\":65536"))
        assertEquals(true, encoded.contains("\"page\":{\"type\":\"FIRST\"}"))
        assertEquals(
            WireDecoding.Decoded(request),
            binding.decodeRequest(WireRequestEnvelope.admit(encoded).admittedRequest()),
        )
    }

    @Test
    fun `returned source line evidence round trips and rejects impossible line spans`() {
        val binding = CanonicalOperationWireBindings.sourceRead
        val result = sourceReadResult()
        val returned =
            result.copy(
                text =
                    SourceTextProjectionDocument.Returned(
                        result.region.selection,
                        ProtocolSourceText.parse("x".repeat(80)).refinedValue(),
                        SourceLineRangeDocument.parse(2, 2).refinedValue(),
                    )
            )
        val outcome =
            OperationOutcome.Complete(
                EvidenceEnvelope(
                    binding.operation.id,
                    readTestGeneration(17).refinedValue(),
                    returned,
                )
            )
        val document = binding.encodeOutcome(outcome).encodedDocument()
        assertEquals(WireDecoding.Decoded(outcome), binding.decodeOutcome(document))
        for (invalid in
            listOf(
                document.replace(
                    "\"lines\":{\"start_inclusive\":2,\"end_inclusive\":2}",
                    "\"lines\":{\"start_inclusive\":0,\"end_inclusive\":2}",
                ),
                document.replace(
                    "\"lines\":{\"start_inclusive\":2,\"end_inclusive\":2}",
                    "\"lines\":{\"start_inclusive\":2,\"end_inclusive\":3}",
                ),
            )) {
            assertEquals(
                WireDecoding.Rejected(WireFailure.InvalidPayload(WireValueRole.RESULT)),
                binding.decodeOutcome(invalid),
            )
        }
    }

    @Test
    fun `canonical source read request and all outcome families round trip`() {
        val binding = CanonicalOperationWireBindings.sourceRead
        val request = sourceReadRequest()
        val result = sourceReadResult()
        val qualification =
            SourceReadQualification.create(
                    SourceEntityCountDocument.parse(0).refinedValue(),
                    listOf(SourceReadLimitationDocument.TEXT_BYTE_LIMIT_REACHED),
                    SourceQualifiedProgressDocument.TerminalIncomplete(
                        SourceTerminalReasonDocument.TEXT_PROJECTION_WITHHELD
                    ),
                )
                .refinedValue()

        val encodedRequest = binding.encodeRequest(request).encodedDocument()
        assertEquals(
            WireDecoding.Decoded(request),
            binding.decodeRequest(WireRequestEnvelope.admit(encodedRequest).admittedRequest()),
        )

        val evidence =
            EvidenceEnvelope(
                binding.operation.id,
                readTestGeneration(17).refinedValue(),
                result,
            )
        listOf(
                OperationOutcome.Complete(evidence),
                OperationOutcome.Qualified(evidence, qualification),
                OperationOutcome.Rejected(SourceReadRejection.SOURCE_SELECTOR_STALE),
            )
            .forEach { outcome ->
                assertEquals(
                    WireDecoding.Decoded(outcome),
                    binding.decodeOutcome(binding.encodeOutcome(outcome).encodedDocument()),
                )
            }
    }

    @Test
    fun `every source read rejection round trips`() {
        val binding = CanonicalOperationWireBindings.sourceRead
        SourceReadRejection.entries.forEach { rejection ->
            val outcome = OperationOutcome.Rejected(rejection)
            assertEquals(
                WireDecoding.Decoded(outcome),
                binding.decodeOutcome(binding.encodeOutcome(outcome).encodedDocument()),
            )
        }
    }

    @Test
    fun `strict request decoder rejects unknown unions additional fields and invalid bounds`() {
        val binding = CanonicalOperationWireBindings.sourceRead
        val encoded = binding.encodeRequest(sourceReadRequest()).encodedDocument()
        val bounded =
            binding
                .encodeRequest(
                    sourceReadRequest().copy(entityLimit = SourceEntityLimitDocument.parse(10).refinedValue())
                )
                .encodedDocument()
        val selector = exactSelectorToken()
        val invalidDocuments =
            listOf(
                encoded.replace("\"type\":\"SYMBOL\"", "\"type\":\"unknown\""),
                encoded.replace(
                    "\"selector\":\"$selector\"",
                    "\"selector\":\"$selector\",\"unknown\":true",
                ),
                bounded.replace("\"entity_limit\":10", "\"entity_limit\":0"),
            )

        invalidDocuments.forEach { invalid ->
            assertEquals(
                WireDecoding.Rejected(WireFailure.InvalidPayload(WireValueRole.REQUEST)),
                binding.decodeRequest(WireRequestEnvelope.admit(invalid).admittedRequest()),
            )
        }
    }

    @Test
    fun `live source snapshot retains its epoch and rejects contradictory publication facts`() {
        val evidence =
            ReadRootSyntax(FileSystems.getDefault())
                .decode(
                    "/workspace",
                    UUID.randomUUID(),
                    4,
                    LiveReadContentView.SAVED_PSI_COMMITTED,
                    1,
                )
                .refinedValue()
        val prior = sourceReadResult()
        val result = prior.copy(snapshot = prior.snapshot.copy(context = SourceSnapshotContextDocument.Live(evidence)))
        val outcome =
            OperationOutcome.Complete(
                EvidenceEnvelope(
                    CanonicalOperationWireBindings.sourceRead.operation.id,
                    EvidenceBasis.Live(evidence),
                    result,
                )
            )
        val document = CanonicalOperationWireBindings.sourceRead.encodeOutcome(outcome).encodedDocument()
        assertEquals(WireDecoding.Decoded(outcome), CanonicalOperationWireBindings.sourceRead.decodeOutcome(document))
        val conflicting =
            document.replace("\"canonical_root\":\"/workspace\"", "\"canonical_root\":\"/workspace\",\"generation\":4")
        assertEquals(
            WireDecoding.Rejected(WireFailure.InvalidPayload(WireValueRole.RESULT)),
            CanonicalOperationWireBindings.sourceRead.decodeOutcome(conflicting),
        )
    }

    private fun sourceReadRequest(): SourceReadRequest =
        SourceReadRequest(
            anchor = SourceReadAnchorDocument.Symbol(text(exactSelectorToken())),
            region = SourceRegionSelectionDocument.Body(SourceBodyKindDocument.CLASS),
            entities =
                SourceEntitySelectionDocument.Matching(
                    SourceContainmentDocument.DIRECT,
                    listOf(
                        SourceEntityFilterDocument.Declarations(
                            listOf(SourceDeclarationKindDocument.FUNCTION),
                            SourceVisibilitySelectionDocument.Exact(listOf(SourceDeclarationVisibilityDocument.PUBLIC)),
                        )
                    ),
                ),
            text = SourceTextRequestDocument.None,
            entityLimit = SourceEntityLimitDocument.parse(250).refinedValue(),
            textByteLimit = SourceTextByteLimitDocument.parse(65_536).refinedValue(),
            page = SourceReadPageDocument.First,
        )

    private fun sourceReadResult(): SourceReadResult {
        val range = SourceSelectionRangeDocument.create(offset(10), offset(90)).refinedValue()
        val selection = SourceSelectionDocument(text("source-selector-v1:fixture"), range)
        return SourceReadResult(
            snapshot =
                SourceSnapshotDocument(
                    canonicalRoot = text("/workspace"),
                    context =
                        SourceSnapshotContextDocument.Published(
                            readTestGeneration(17).refinedValue(),
                            text("source-state:v1"),
                        ),
                    file = text("src/Target.kt"),
                    textIdentity = text("text-identity:v1"),
                    coordinateUnit = SourceCoordinateUnitDocument.UTF16_CODE_UNIT,
                    length = SourceLengthDocument.parse(100).refinedValue(),
                ),
            region = SourceRegionDocument(SourceRegionKindDocument.CLASS_BODY, selection),
            entities = BoundedProtocolList.create(emptyList<SourceEntityDocument>()).refinedValue(),
            text = SourceTextProjectionDocument.NotRequested,
        )
    }

    private fun offset(raw: Int): ProtocolOffset = ProtocolOffset.parse(raw).refinedValue()

    private fun text(raw: String): ProtocolText = ProtocolText.parse(raw).refinedValue()

    private fun exactSelectorToken(): String {
        val payload = "{}".toByteArray(StandardCharsets.UTF_8)
        val encoded = Base64.getUrlEncoder().withoutPadding().encodeToString(payload)
        val digest =
            MessageDigest.getInstance("SHA-256").digest(payload).joinToString("") { byte ->
                (byte.toInt() and 0xff).toString(16).padStart(2, '0')
            }
        return "exact:v2:$encoded:$digest"
    }

    private fun <Strong, Failure> Refinement<Strong, Failure>.refinedValue(): Strong =
        when (this) {
            is Refinement.Refined -> value
            is Refinement.Rejected -> error("Expected refined value, got $failure")
        }

    private fun WireEncoding.encodedDocument(): String =
        when (this) {
            is WireEncoding.Encoded -> document
            is WireEncoding.Rejected -> error("Expected encoded document, got $failure")
        }

    private fun WireRequestAdmission.admittedRequest(): AdmittedWireRequest =
        when (this) {
            is WireRequestAdmission.Admitted -> request
            is WireRequestAdmission.Rejected -> error("Expected admitted request, got $failure")
        }
}
