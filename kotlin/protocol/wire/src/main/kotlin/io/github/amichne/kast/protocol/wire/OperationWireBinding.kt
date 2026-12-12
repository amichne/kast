@file:OptIn(io.github.amichne.kast.evidence.read.EvidenceCodec::class)

package io.github.amichne.kast.protocol.wire

import io.github.amichne.kast.evidence.read.CompleteFields
import io.github.amichne.kast.evidence.read.DecodedBasis
import io.github.amichne.kast.evidence.read.GenerationField
import io.github.amichne.kast.evidence.read.QualifiedFields
import io.github.amichne.kast.kernel.EvidenceBasis
import io.github.amichne.kast.kernel.EvidenceEnvelope
import io.github.amichne.kast.kernel.LiveReadContentView
import io.github.amichne.kast.kernel.LiveReadEvidence
import io.github.amichne.kast.kernel.OperationOutcome
import io.github.amichne.kast.kernel.Refinement
import io.github.amichne.kast.platform.filesystem.nativeReadRootSyntax
import io.github.amichne.kast.protocol.contract.CanonicalOperation
import io.github.amichne.kast.protocol.contract.CanonicalOperationResolution
import io.github.amichne.kast.protocol.contract.OperationQualification
import io.github.amichne.kast.protocol.contract.OperationRejection
import io.github.amichne.kast.protocol.contract.OperationRequest
import io.github.amichne.kast.protocol.contract.OperationResult
import io.github.amichne.kast.protocol.contract.SchemaIdentity
import io.github.amichne.kast.protocol.registry.OperationDefinition
import java.util.UUID
import kotlinx.serialization.KSerializer
import kotlinx.serialization.SerializationException
import kotlinx.serialization.json.JsonElement

/** Public construction boundary for bindings backed only by compiler-generated serializers. */
object GeneratedOperationWireBindingFactory {
    private val codecFactory = GeneratedWireCodecFactory(wireJson)

    /**
     * Proof transition: `OperationDefinition + four generated KSerializer values -> OperationWireBinding`.
     *
     * Establishes one binding whose request, result, qualification, and rejection documents all cross the shared wire
     * JSON boundary through the supplied compiler-generated factories. Raw JSON elements remain private to the
     * resulting codecs.
     */
    fun <
        Request : OperationRequest,
        Result : OperationResult,
        Qualification : OperationQualification,
        Rejection : OperationRejection,
    > create(
        definition: OperationDefinition<Request, Result, *, Qualification, Rejection>,
        request: KSerializer<Request>,
        result: KSerializer<Result>,
        qualification: KSerializer<Qualification>,
        rejection: KSerializer<Rejection>,
    ): OperationWireBinding<Request, Result, Qualification, Rejection> =
        OperationWireBinding(
            definition,
            GeneratedOperationSerializers(
                request = codecFactory.create(request),
                result = codecFactory.create(result),
                qualification = codecFactory.create(qualification),
                rejection = codecFactory.create(rejection),
            ),
        )
}

/** A typed operation definition paired with generated serializers for every wire value. */
class OperationWireBinding<
    Request : OperationRequest,
    Result : OperationResult,
    Qualification : OperationQualification,
    Rejection : OperationRejection,
>
internal constructor(
    val definition: OperationDefinition<Request, Result, *, Qualification, Rejection>,
    private val serializers: GeneratedOperationSerializers<Request, Result, Qualification, Rejection>,
) {
    internal val contractDescriptors: List<kotlinx.serialization.descriptors.SerialDescriptor>
        get() =
            serializers.request.descriptors +
                serializers.result.descriptors +
                serializers.qualification.descriptors +
                serializers.rejection.descriptors

    val operation: CanonicalOperation
        get() = definition.operation

    val schema: SchemaIdentity
        get() = definition.schema

    val minimumResponseBytes: WireResponseByteMinimum by lazy {
        WireResponseByteMinimum.forOperation(schema, operation)
    }

    fun encodeRequest(request: Request): WireEncoding =
        when (val encoded = serializers.request.encode(request, WireValueRole.REQUEST)) {
            is WireValueEncoding.Encoded -> encodeEnvelope(WireBodyDocument.Request(encoded.value))
            is WireValueEncoding.Rejected -> WireEncoding.Rejected(encoded.failure)
        }

    /**
     * Proof transition: `AdmittedWireRequest -> WireDecoding<Request>`.
     *
     * Establishes that the admitted request names this binding's exact schema and canonical operation before returning
     * a generated-serializer-decoded request. [WireFailure] is the closed expected failure. Raw request fields may
     * leave this type only through the operation handler boundary.
     */
    fun decodeRequest(request: AdmittedWireRequest): WireDecoding<Request> {
        when (val admission = admitBindingIdentity(request.schema, request.operation)) {
            BindingIdentityAdmission.Admitted -> Unit
            is BindingIdentityAdmission.Rejected -> return WireDecoding.Rejected(admission.failure)
        }
        return serializers.request.decode(request.value, WireValueRole.REQUEST)
    }

    fun encodeOutcome(outcome: OperationOutcome<Result, Qualification, Rejection>): WireEncoding =
        when (outcome) {
            is OperationOutcome.Complete -> encodeComplete(outcome.evidence)
            is OperationOutcome.Qualified -> encodeQualified(outcome.evidence, outcome.qualification)
            is OperationOutcome.Rejected -> encodeRejected(outcome.reason)
        }

    /**
     * Proof transition: `String -> WireDecoding<OperationOutcome<Result, Qualification, Rejection>>`.
     *
     * Establishes this binding's schema, canonical operation, evidence generation, generated payload types, and closed
     * semantic outcome variant. [WireFailure] is the closed expected failure. Raw fields may leave this type only
     * through the external result-projection boundary.
     */
    fun decodeOutcome(document: String): WireDecoding<OperationOutcome<Result, Qualification, Rejection>> {
        val envelope =
            when (val admission = admitWireEnvelope(document)) {
                is WireEnvelopeAdmission.Admitted -> admission.envelope
                is WireEnvelopeAdmission.Rejected -> return WireDecoding.Rejected(admission.failure)
            }
        when (val admission = admitBindingIdentity(envelope.schema, envelope.operation)) {
            BindingIdentityAdmission.Admitted -> Unit
            is BindingIdentityAdmission.Rejected -> return WireDecoding.Rejected(admission.failure)
        }
        val body = envelope.body
        return when (body) {
            is WireBodyDocument.Complete -> decodeComplete(body)
            is WireBodyDocument.Qualified -> decodeQualified(body)
            is WireBodyDocument.Rejected -> decodeRejected(body)
            is WireBodyDocument.Request ->
                WireDecoding.Rejected(
                    WireFailure.UnexpectedBody(
                        setOf(
                            WireBodyKind.COMPLETE,
                            WireBodyKind.QUALIFIED,
                            WireBodyKind.REJECTED,
                        ),
                        WireBodyKind.REQUEST,
                    )
                )
        }
    }

    private fun encodeComplete(evidence: EvidenceEnvelope<Result>): WireEncoding {
        val mismatch = evidenceOperationMismatch(evidence)
        if (mismatch is EvidenceOperationAdmission.Rejected) {
            return WireEncoding.Rejected(mismatch.failure)
        }
        if (!evidence.payload.retainsEvidenceBasis(evidence.basis)) {
            return WireEncoding.Rejected(WireFailure.InvalidPayload(WireValueRole.RESULT))
        }
        when (val admission = serializers.validateComplete(evidence.payload)) {
            is Refinement.Refined -> Unit
            is Refinement.Rejected -> return WireEncoding.Rejected(admission.failure)
        }
        return when (val result = serializers.result.encode(evidence.payload, WireValueRole.RESULT)) {
            is WireValueEncoding.Encoded ->
                encodeEnvelope(
                    when (val basis = evidence.basis) {
                        is EvidenceBasis.Published ->
                            WireBodyDocument.Complete(
                                CompleteFields(GenerationField.published(basis.generation), result.value)
                            )
                        is EvidenceBasis.Live ->
                            WireBodyDocument.Complete(
                                CompleteFields(result = result.value, live = basis.evidence.document())
                            )
                    }
                )
            is WireValueEncoding.Rejected -> WireEncoding.Rejected(result.failure)
        }
    }

    private fun encodeQualified(
        evidence: EvidenceEnvelope<Result>,
        qualification: Qualification,
    ): WireEncoding {
        val mismatch = evidenceOperationMismatch(evidence)
        if (mismatch is EvidenceOperationAdmission.Rejected) {
            return WireEncoding.Rejected(mismatch.failure)
        }
        if (!evidence.payload.retainsEvidenceBasis(evidence.basis)) {
            return WireEncoding.Rejected(WireFailure.InvalidPayload(WireValueRole.RESULT))
        }
        val result =
            when (val encoded = serializers.result.encode(evidence.payload, WireValueRole.RESULT)) {
                is WireValueEncoding.Encoded -> encoded.value
                is WireValueEncoding.Rejected -> return WireEncoding.Rejected(encoded.failure)
            }
        return when (
            val encoded =
                serializers.qualification.encode(
                    qualification,
                    WireValueRole.QUALIFICATION,
                )
        ) {
            is WireValueEncoding.Encoded ->
                encodeEnvelope(
                    when (val basis = evidence.basis) {
                        is EvidenceBasis.Published ->
                            WireBodyDocument.Qualified(
                                QualifiedFields(GenerationField.published(basis.generation), result, encoded.value)
                            )
                        is EvidenceBasis.Live ->
                            WireBodyDocument.Qualified(
                                QualifiedFields(
                                    result = result,
                                    qualification = encoded.value,
                                    live = basis.evidence.document(),
                                )
                            )
                    }
                )
            is WireValueEncoding.Rejected -> WireEncoding.Rejected(encoded.failure)
        }
    }

    private fun encodeRejected(rejection: Rejection): WireEncoding =
        when (val encoded = serializers.rejection.encode(rejection, WireValueRole.REJECTION)) {
            is WireValueEncoding.Encoded ->
                encodeEnvelope(WireBodyDocument.Rejected(encoded.value, serializers.rejectionBudget.project(rejection)))
            is WireValueEncoding.Rejected -> WireEncoding.Rejected(encoded.failure)
        }

    private fun decodeComplete(
        body: WireBodyDocument.Complete
    ): WireDecoding<OperationOutcome<Result, Qualification, Rejection>> =
        when (val evidence = decodeEvidence(body.fields.readBasis(), body.fields.result)) {
            is WireDecoding.Decoded ->
                when (val admission = serializers.validateComplete(evidence.value.payload)) {
                    is Refinement.Refined -> WireDecoding.Decoded(OperationOutcome.Complete(evidence.value))
                    is Refinement.Rejected -> WireDecoding.Rejected(admission.failure)
                }
            is WireDecoding.Rejected -> evidence
        }

    private fun decodeQualified(
        body: WireBodyDocument.Qualified
    ): WireDecoding<OperationOutcome<Result, Qualification, Rejection>> {
        val evidence =
            when (val decoded = decodeEvidence(body.fields.readBasis(), body.fields.result)) {
                is WireDecoding.Decoded -> decoded.value
                is WireDecoding.Rejected -> return decoded
            }
        return when (
            val qualification =
                serializers.qualification.decode(
                    body.fields.qualification,
                    WireValueRole.QUALIFICATION,
                )
        ) {
            is WireDecoding.Decoded -> WireDecoding.Decoded(OperationOutcome.Qualified(evidence, qualification.value))
            is WireDecoding.Rejected -> qualification
        }
    }

    private fun decodeRejected(
        body: WireBodyDocument.Rejected
    ): WireDecoding<OperationOutcome<Result, Qualification, Rejection>> =
        when (val rejection = serializers.rejection.decode(body.rejection, WireValueRole.REJECTION)) {
            is WireDecoding.Decoded ->
                when (val budget = body.executionBudget) {
                    io.github.amichne.kast.protocol.contract.ExecutionBudgetPresence.Absent ->
                        WireDecoding.Decoded(OperationOutcome.Rejected(rejection.value))
                    is io.github.amichne.kast.protocol.contract.ExecutionBudgetPresence.Present ->
                        when (val admitted = serializers.rejectionBudget.admit(rejection.value, budget.report)) {
                            is WireDocumentConversion.Converted ->
                                WireDecoding.Decoded(OperationOutcome.Rejected(admitted.value))
                            WireDocumentConversion.Rejected ->
                                WireDecoding.Rejected(WireFailure.InvalidPayload(WireValueRole.REJECTION))
                        }
                }
            is WireDecoding.Rejected -> rejection
        }

    /**
     * Proof transition: `DecodedBasis + JsonElement -> WireDecoding<EvidenceEnvelope<Result>>`.
     *
     * Establishes a non-negative evidence generation, this binding's canonical operation, and a
     * generated-serializer-decoded result. [WireFailure] is the closed expected failure. Raw wire values do not escape
     * this boundary.
     */
    private fun decodeEvidence(
        decoded: DecodedBasis<LiveEvidenceDocument>,
        rawResult: JsonElement,
    ): WireDecoding<EvidenceEnvelope<Result>> {
        val basis =
            when (decoded) {
                is DecodedBasis.Published -> EvidenceBasis.Published(decoded.generation)
                is DecodedBasis.InvalidGeneration ->
                    return WireDecoding.Rejected(WireFailure.InvalidEvidenceGeneration(decoded.failure))
                is DecodedBasis.Live ->
                    when (val admitted = decoded.document.admit()) {
                        is Refinement.Refined -> EvidenceBasis.Live(admitted.value)
                        is Refinement.Rejected -> return WireDecoding.Rejected(WireFailure.MalformedEnvelope)
                    }
                DecodedBasis.ConflictingOrMissing -> return WireDecoding.Rejected(WireFailure.MalformedEnvelope)
            }
        return when (val result = serializers.result.decode(rawResult, WireValueRole.RESULT)) {
            is WireDecoding.Decoded ->
                if (result.value.retainsEvidenceBasis(basis)) {
                    WireDecoding.Decoded(EvidenceEnvelope(operation.id, basis, result.value))
                } else {
                    WireDecoding.Rejected(WireFailure.InvalidPayload(WireValueRole.RESULT))
                }
            is WireDecoding.Rejected -> result
        }
    }

    /**
     * Proof transition: `SchemaIdentity + CanonicalOperation -> BindingIdentityAdmission`.
     *
     * Establishes this binding's exact schema and operation pair. [WireFailure.UnknownSchema] and
     * [WireFailure.UnexpectedOperation] are the closed expected failures. Raw identity extraction is permitted only at
     * [WireRequestEnvelope] and outcome-envelope admission.
     */
    private fun admitBindingIdentity(
        observedSchema: SchemaIdentity,
        observedOperation: CanonicalOperation,
    ): BindingIdentityAdmission {
        if (observedSchema != schema) {
            return BindingIdentityAdmission.Rejected(WireFailure.UnknownSchema(observedSchema))
        }
        if (observedOperation != operation) {
            return BindingIdentityAdmission.Rejected(WireFailure.UnexpectedOperation(operation, observedOperation))
        }
        return BindingIdentityAdmission.Admitted
    }

    private fun encodeEnvelope(body: WireBodyDocument): WireEncoding =
        try {
            WireEncoding.Encoded(
                wireJson.encodeToString(
                    WireEnvelopeDocument.serializer(),
                    WireEnvelopeDocument(schema.value, operation.id.value, body),
                )
            )
        } catch (_: SerializationException) {
            WireEncoding.Rejected(WireFailure.PayloadEncodingFailed(body.valueRole()))
        }

    private fun evidenceOperationMismatch(evidence: EvidenceEnvelope<Result>): EvidenceOperationAdmission =
        if (evidence.operation == operation.id) {
            EvidenceOperationAdmission.Admitted
        } else {
            when (val resolution = CanonicalOperation.resolve(evidence.operation)) {
                is CanonicalOperationResolution.Known ->
                    EvidenceOperationAdmission.Rejected(
                        WireFailure.UnexpectedOperation(operation, resolution.operation)
                    )
                is CanonicalOperationResolution.Unknown ->
                    EvidenceOperationAdmission.Rejected(WireFailure.UnknownOperation(resolution.id))
            }
        }
}

private sealed interface BindingIdentityAdmission {
    data object Admitted : BindingIdentityAdmission

    data class Rejected(val failure: WireFailure) : BindingIdentityAdmission
}

private sealed interface EvidenceOperationAdmission {
    data object Admitted : EvidenceOperationAdmission

    data class Rejected(val failure: WireFailure) : EvidenceOperationAdmission
}

internal fun LiveReadEvidence.document() =
    LiveEvidenceDocument(
        workspaceRoot,
        host.toString(),
        epoch,
        contentView.name,
        version,
    )

internal fun LiveEvidenceDocument.admit(): Refinement<LiveReadEvidence, Unit> {
    val hostIdentity =
        try {
            UUID.fromString(host).takeIf { it.toString() == host }
        } catch (_: IllegalArgumentException) {
            null
        } ?: return Refinement.Rejected(Unit)
    val view = LiveReadContentView.entries.singleOrNull { it.name == contentView } ?: return Refinement.Rejected(Unit)
    return when (val admitted = nativeReadRootSyntax.decode(root, hostIdentity, epoch, view, version)) {
        is Refinement.Refined -> admitted
        is Refinement.Rejected -> Refinement.Rejected(Unit)
    }
}
