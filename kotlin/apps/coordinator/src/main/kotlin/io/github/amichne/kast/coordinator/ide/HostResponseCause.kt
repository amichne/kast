package io.github.amichne.kast.coordinator.ide

import io.github.amichne.kast.kernel.EvidenceGenerationFailure
import io.github.amichne.kast.kernel.PermanentIdentityFailure
import io.github.amichne.kast.protocol.contract.CanonicalOperation
import io.github.amichne.kast.protocol.contract.ImpactAccountingFailure
import io.github.amichne.kast.protocol.contract.SchemaIdentityFailure
import io.github.amichne.kast.protocol.wire.WireBodyKind
import io.github.amichne.kast.protocol.wire.WireFailure
import io.github.amichne.kast.protocol.wire.WireValueRole
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable

/** Unknown identities are classified without exposing their raw, unadmitted input. */
@Serializable
internal sealed interface HostResponseCause {
    @Serializable @SerialName("STRICT_JSON") data object StrictJson : HostResponseCause

    @Serializable
    @SerialName("PREPARED_COMPLETION")
    data class Completion(
        val operation: CanonicalOperation,
        val kind: HostCompletionFailureKind,
        val cause: Wire,
    ) : HostResponseCause

    @Serializable sealed interface Wire : HostResponseCause

    @Serializable @SerialName("ADMISSION") data class Admission(val failure: HostFailure) : HostResponseCause

    @Serializable @SerialName("LIVE_BASIS") data class Basis(val reason: HostResponseBasisFailure) : HostResponseCause

    @Serializable @SerialName("MALFORMED_ENVELOPE") data object MalformedEnvelope : HostResponseCause.Wire

    @Serializable
    @SerialName("INVALID_IMPACT_ACCOUNTING")
    data class Accounting(val cause: ImpactAccountingFailure) : HostResponseCause.Wire

    @Serializable
    @SerialName("INVALID_SCHEMA_IDENTITY")
    data class Schema(val cause: SchemaIdentityFailure) : HostResponseCause.Wire

    @Serializable @SerialName("UNKNOWN_SCHEMA") data object UnknownSchema : HostResponseCause.Wire

    @Serializable
    @SerialName("INVALID_OPERATION_IDENTITY")
    data class OperationIdentity(val cause: PermanentIdentityFailure) : HostResponseCause.Wire

    @Serializable @SerialName("UNKNOWN_OPERATION") data object UnknownOperation : HostResponseCause.Wire

    @Serializable
    @SerialName("UNEXPECTED_OPERATION")
    data class Operation(val expected: CanonicalOperation, val observed: CanonicalOperation) : HostResponseCause.Wire

    @Serializable
    @SerialName("UNEXPECTED_BODY")
    data class Body(val expected: Set<WireBodyKind>, val observed: WireBodyKind) : HostResponseCause.Wire

    @Serializable
    @SerialName("INVALID_EVIDENCE_GENERATION")
    data class Generation(val cause: EvidenceGenerationFailure) : HostResponseCause.Wire

    @Serializable @SerialName("INVALID_PAYLOAD") data class Payload(val role: WireValueRole) : HostResponseCause.Wire

    @Serializable
    @SerialName("PAYLOAD_ENCODING_FAILED")
    data class Encoding(val role: WireValueRole) : HostResponseCause.Wire
}

@Serializable
internal enum class HostCompletionFailureKind {
    REQUEST_ENCODING_FAILED,
    RESPONSE_DECODING_FAILED,
}

internal fun WireFailure.responseCause(): HostResponseCause.Wire =
    when (this) {
        is WireFailure.InvalidImpactAccounting -> HostResponseCause.Accounting(cause)
        WireFailure.MalformedEnvelope -> HostResponseCause.MalformedEnvelope
        is WireFailure.InvalidSchemaIdentity -> HostResponseCause.Schema(failure)
        is WireFailure.UnknownSchema -> HostResponseCause.UnknownSchema
        is WireFailure.InvalidOperationIdentity -> HostResponseCause.OperationIdentity(failure)
        is WireFailure.UnknownOperation -> HostResponseCause.UnknownOperation
        is WireFailure.UnexpectedOperation -> HostResponseCause.Operation(expected, observed)
        is WireFailure.UnexpectedBody -> HostResponseCause.Body(expected, observed)
        is WireFailure.InvalidEvidenceGeneration -> HostResponseCause.Generation(failure)
        is WireFailure.InvalidPayload -> HostResponseCause.Payload(role)
        is WireFailure.PayloadEncodingFailed -> HostResponseCause.Encoding(role)
    }
