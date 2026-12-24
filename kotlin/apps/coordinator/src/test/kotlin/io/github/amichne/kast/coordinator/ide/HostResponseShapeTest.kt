package io.github.amichne.kast.coordinator.ide

import io.github.amichne.kast.kernel.EvidenceGenerationFailure
import io.github.amichne.kast.kernel.PermanentIdentityFailure
import io.github.amichne.kast.kernel.Refinement
import io.github.amichne.kast.protocol.contract.CanonicalOperation
import io.github.amichne.kast.protocol.contract.ImpactAccountingFailure
import io.github.amichne.kast.protocol.contract.SchemaIdentity
import io.github.amichne.kast.protocol.contract.SchemaIdentityFailure
import io.github.amichne.kast.protocol.wire.WireBodyKind
import io.github.amichne.kast.protocol.wire.WireFailure
import io.github.amichne.kast.protocol.wire.WireValueRole
import io.github.amichne.kast.protocol.wire.presentation.OperationProjectionFailure
import java.io.ByteArrayOutputStream
import java.io.PrintStream
import java.util.UUID
import kotlinx.serialization.SerializationException
import kotlinx.serialization.builtins.ListSerializer
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertThrows
import org.junit.jupiter.api.Test

class HostResponseShapeTest {
    @Test
    fun `private stage records encode independent closed shapes`() {
        val encoded =
            responseEvidenceJson.encodeToString(
                ListSerializer(HostResponseActivity.serializer()),
                activityCases(),
            )
        assertEquals(expected("evidence.json"), responseEvidenceJson.parseToJsonElement(encoded))
    }

    @Test
    fun `all canonical wire failure variants retain finite causes without unknown identity text`() {
        val encoded =
            responseEvidenceJson.encodeToString(
                ListSerializer(HostResponseCause.serializer()),
                wireCases().map { it.responseCause() },
            )
        assertEquals(expected("wire-causes.json"), responseEvidenceJson.parseToJsonElement(encoded))
    }

    @Test
    fun `unknown evidence discriminator cannot acquire a stage outcome`() {
        assertThrows(SerializationException::class.java) {
            val _ =
                responseEvidenceJson.decodeFromString(
                    HostResponseEvidence.serializer(),
                    checkNotNull(javaClass.getResource("/host-response/unknown-evidence.json")).readText(),
                )
        }
    }

    @Test
    fun `effect observer emits only the independent bounded activity document`() {
        val output = ByteArrayOutputStream()
        val descriptor =
            HostDescriptor(
                (HostedEndpointOwnerPid.parse("123") as Refinement.Refined).value,
                UUID.fromString("00000000-0000-0000-0000-000000000001"),
            )
        PrintStream(output).use { stream ->
            JsonLineHostResponseObserver(
                    descriptor,
                    HostOperation.Status,
                    stream,
                    io.github.amichne.kast.distribution.contract.configuration.ConfigurationSwitch.ENABLED,
                )
                .record(HostResponseEvidence.Frame(80342, 65536, HostResponseFrameOutcome.OVER_LIMIT))
        }
        assertEquals(
            expected("emitted-over-limit.json"),
            responseEvidenceJson.parseToJsonElement(output.toString(Charsets.UTF_8)),
        )
    }

    private fun activityCases(): List<HostResponseActivity> =
        (framingCases() + decodedCases() + rejectionCases()).map {
            HostResponseActivity(123, HostResponseOperation.QUERY_RUN, it)
        }

    private fun framingCases(): List<HostResponseEvidence> =
        listOf(
            HostResponseEvidence.Frame(3, 65536, HostResponseFrameOutcome.ADMITTED),
            HostResponseEvidence.Frame(0, 65536, HostResponseFrameOutcome.NONPOSITIVE),
            HostResponseEvidence.Frame(80342, 65536, HostResponseFrameOutcome.OVER_LIMIT),
            HostResponseEvidence.Body(3, 3, HostResponseBodyOutcome.DRAINED),
            HostResponseEvidence.Body(3, 1, HostResponseBodyOutcome.TRUNCATED),
        )

    private fun decodedCases(): List<HostResponseEvidence> =
        listOf(
            HostResponseEvidence.Decoded(HostResponseDecodeOutcome.RECEIVED),
            HostResponseEvidence.Decoded(HostResponseDecodeOutcome.SEMANTIC),
            HostResponseEvidence.Decoded(HostResponseDecodeOutcome.HOST_REJECTED),
        )

    private fun rejectionCases(): List<HostResponseEvidence> =
        listOf(
            HostDecodedResponse.rejected(HostResponseDecodeFailure.StrictJson).evidence,
            HostDecodedResponse.rejected(HostResponseDecodeFailure.Wire(WireFailure.MalformedEnvelope)).evidence,
        ) +
            basisCases() +
            completionCases() +
            listOf(HostDecodedResponse.fromExchange(HostExchange.Rejected(HostFailure.SCHEMA_UNAVAILABLE)).evidence)

    private fun basisCases(): List<HostResponseEvidence> =
        listOf(
                HostResponseBasisFailure.PUBLISHED,
                HostResponseBasisFailure.ROOT_MISMATCH,
                HostResponseBasisFailure.HOST_MISMATCH,
            )
            .map { HostDecodedResponse.rejected(HostResponseDecodeFailure.Basis(it)).evidence }

    private fun completionCases(): List<HostResponseEvidence> =
        listOf(
            HostDecodedResponse.rejected(
                    HostResponseDecodeFailure.Completion(
                        OperationProjectionFailure.RequestEncodingFailed(
                            CanonicalOperation.QUERY_RUN,
                            WireFailure.InvalidPayload(WireValueRole.REQUEST),
                        )
                    )
                )
                .evidence,
            HostDecodedResponse.rejected(
                    HostResponseDecodeFailure.Completion(
                        OperationProjectionFailure.ResponseDecodingFailed(
                            CanonicalOperation.DIAGNOSTIC_CHECK,
                            WireFailure.InvalidImpactAccounting(ImpactAccountingFailure.MISSING_VALUE_ACCOUNTING),
                        )
                    )
                )
                .evidence,
        )

    private fun wireCases(): List<WireFailure> =
        listOf(
            WireFailure.MalformedEnvelope,
            WireFailure.InvalidImpactAccounting(ImpactAccountingFailure.COMPLETION_NOT_CONSERVED),
            WireFailure.InvalidSchemaIdentity(SchemaIdentityFailure.BLANK),
            WireFailure.UnknownSchema((SchemaIdentity.parse("unreviewed.identity") as Refinement.Refined).value),
            WireFailure.InvalidOperationIdentity(PermanentIdentityFailure.INVALID_FORMAT),
            WireFailure.UnknownOperation(CanonicalOperation.QUERY_RUN.id),
            WireFailure.UnexpectedOperation(CanonicalOperation.QUERY_RUN, CanonicalOperation.SOURCE_READ),
            WireFailure.UnexpectedBody(setOf(WireBodyKind.PARTIAL), WireBodyKind.COMPLETE),
            WireFailure.InvalidEvidenceGeneration(EvidenceGenerationFailure.NEGATIVE),
            WireFailure.InvalidPayload(WireValueRole.RESULT),
            WireFailure.PayloadEncodingFailed(WireValueRole.REJECTION),
        )

    private fun expected(name: String) =
        responseEvidenceJson.parseToJsonElement(checkNotNull(javaClass.getResource("/host-response/$name")).readText())
}
