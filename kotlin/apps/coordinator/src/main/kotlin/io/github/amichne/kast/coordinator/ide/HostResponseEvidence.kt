package io.github.amichne.kast.coordinator.ide

import io.github.amichne.kast.protocol.wire.WireFailure
import io.github.amichne.kast.protocol.wire.presentation.OperationProjectionFailure
import java.io.PrintStream
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json

@Serializable
internal enum class HostResponseOperation {
    STATUS,
    CLASSES,
    SUPERTYPE,
    QUERY_RUN,
    SOURCE_READ,
    DIAGNOSTIC_CHECK,
    DECLARED_EFFECTS_CHECK,
    CALL_REPLACEMENT_PLAN,
    INSPECTION_RUN,
    CHANGE_PLAN,
    CHANGE_APPLY,
    CHANGE_RECOVER,
    CHANGE_RESTORE,
    CHANGE_CLEANUP,
}

internal fun HostOperation.responseOperation(): HostResponseOperation =
    when (this) {
        HostOperation.Status -> HostResponseOperation.STATUS
        is HostOperation.Classes -> HostResponseOperation.CLASSES
        is HostOperation.Supertype -> HostResponseOperation.SUPERTYPE
        is HostOperation.Read ->
            when (kind) {
                HostReadOperation.QUERY_RUN -> HostResponseOperation.QUERY_RUN
                HostReadOperation.SOURCE_READ -> HostResponseOperation.SOURCE_READ
                HostReadOperation.DIAGNOSTIC_CHECK -> HostResponseOperation.DIAGNOSTIC_CHECK
                HostReadOperation.DECLARED_EFFECTS_CHECK -> HostResponseOperation.DECLARED_EFFECTS_CHECK
                HostReadOperation.CALL_REPLACEMENT_PLAN -> HostResponseOperation.CALL_REPLACEMENT_PLAN
                HostReadOperation.INSPECTION_RUN -> HostResponseOperation.INSPECTION_RUN
            }
        is HostOperation.Plan -> HostResponseOperation.CHANGE_PLAN
        is HostOperation.Restore -> HostResponseOperation.CHANGE_RESTORE
        is HostOperation.Cleanup -> HostResponseOperation.CHANGE_CLEANUP
        is HostOperation.Mutation ->
            when (kind) {
                HostedMutationOperation.CHANGE_APPLY -> HostResponseOperation.CHANGE_APPLY
                HostedMutationOperation.CHANGE_RECOVER -> HostResponseOperation.CHANGE_RECOVER
            }
    }

@Serializable
internal enum class HostResponseFrameOutcome {
    ADMITTED,
    NONPOSITIVE,
    OVER_LIMIT,
}

@Serializable
internal enum class HostResponseBodyOutcome {
    DRAINED,
    TRUNCATED,
}

@Serializable
internal enum class HostResponseDecodeOutcome {
    RECEIVED,
    SEMANTIC,
    HOST_REJECTED,
}

@Serializable
internal enum class HostResponseStage {
    STRICT_JSON,
    CANONICAL_WIRE,
    LIVE_BASIS,
    PREPARED_COMPLETION,
    RESPONSE_ADMISSION,
}

@Serializable
internal enum class HostResponseBasisFailure {
    PUBLISHED,
    ROOT_MISMATCH,
    HOST_MISMATCH,
}

/** Private byte and finite admission evidence. No body, paths, handles or exception text. */
@Serializable
internal sealed interface HostResponseEvidence {
    @Serializable
    @SerialName("HOST_RESPONSE_FRAME")
    data class Frame(val announcedBytes: Int, val maximumBytes: Int, val outcome: HostResponseFrameOutcome) :
        HostResponseEvidence

    @Serializable
    @SerialName("HOST_RESPONSE_BODY")
    data class Body(val announcedBytes: Int, val drainedBytes: Int, val outcome: HostResponseBodyOutcome) :
        HostResponseEvidence

    @Serializable
    @SerialName("HOST_RESPONSE_DECODED")
    data class Decoded(val outcome: HostResponseDecodeOutcome) : HostResponseEvidence

    @Serializable
    @SerialName("HOST_RESPONSE_REJECTED")
    data class Rejected(
        val stage: HostResponseStage,
        val failure: HostFailure,
        val cause: HostResponseCause,
    ) : HostResponseEvidence
}

@Serializable
internal data class HostResponseActivity(
    val hostPid: Long,
    val operation: HostResponseOperation,
    val evidence: HostResponseEvidence,
)

internal fun interface HostResponseObserver {
    fun record(evidence: HostResponseEvidence)
}

internal class JsonLineHostResponseObserver(
    private val descriptor: HostDescriptor,
    private val operation: HostOperation,
    private val output: PrintStream,
    private val debug: io.github.amichne.kast.distribution.contract.configuration.ConfigurationSwitch =
        io.github.amichne.kast.distribution.contract.configuration.ConfigurationSwitch.DISABLED,
) : HostResponseObserver {
    override fun record(evidence: HostResponseEvidence) {
        if (debug != io.github.amichne.kast.distribution.contract.configuration.ConfigurationSwitch.ENABLED) return
        output.println(
            responseEvidenceJson.encodeToString(
                HostResponseActivity.serializer(),
                HostResponseActivity(descriptor.hostPid, operation.responseOperation(), evidence),
            )
        )
    }
}

internal val responseEvidenceJson = Json { encodeDefaults = true }

/** A pure decoder retains its exact finite cause before the effect adapter projects it. */
internal sealed interface HostResponseDecodeFailure {
    val stage: HostResponseStage
    val failure: HostFailure
        get() = HostFailure.RESPONSE_REJECTED

    val cause: HostResponseCause

    data object StrictJson : HostResponseDecodeFailure {
        override val stage = HostResponseStage.STRICT_JSON
        override val cause = HostResponseCause.StrictJson
    }

    data class Wire(val original: WireFailure) : HostResponseDecodeFailure {
        override val stage = HostResponseStage.CANONICAL_WIRE
        override val cause
            get() = original.responseCause()
    }

    data class Basis(val reason: HostResponseBasisFailure) : HostResponseDecodeFailure {
        override val stage = HostResponseStage.LIVE_BASIS
        override val cause = HostResponseCause.Basis(reason)
    }

    data class Completion(val original: OperationProjectionFailure) : HostResponseDecodeFailure {
        override val stage = HostResponseStage.PREPARED_COMPLETION
        override val cause =
            when (original) {
                is OperationProjectionFailure.RequestEncodingFailed ->
                    HostResponseCause.Completion(
                        original.operation,
                        HostCompletionFailureKind.REQUEST_ENCODING_FAILED,
                        original.failure.responseCause(),
                    )
                is OperationProjectionFailure.ResponseDecodingFailed ->
                    HostResponseCause.Completion(
                        original.operation,
                        HostCompletionFailureKind.RESPONSE_DECODING_FAILED,
                        original.failure.responseCause(),
                    )
            }
    }

    data class Admission(override val failure: HostFailure) : HostResponseDecodeFailure {
        override val stage = HostResponseStage.RESPONSE_ADMISSION
        override val cause = HostResponseCause.Admission(failure)
    }
}

internal class HostDecodedResponse
private constructor(
    val exchange: HostExchange,
    val evidence: HostResponseEvidence,
) {
    companion object {
        fun rejected(cause: HostResponseDecodeFailure): HostDecodedResponse =
            withExchange(HostExchange.Rejected(cause.failure), cause)

        fun withExchange(
            exchange: HostExchange,
            cause: HostResponseDecodeFailure,
        ): HostDecodedResponse =
            if (exchange is HostExchange.Rejected)
                HostDecodedResponse(
                    exchange,
                    HostResponseEvidence.Rejected(cause.stage, exchange.failure, cause.cause),
                )
            else fromExchange(exchange)

        fun fromExchange(exchange: HostExchange): HostDecodedResponse =
            when (exchange) {
                is HostExchange.Rejected -> rejected(HostResponseDecodeFailure.Admission(exchange.failure))
                is HostExchange.Received ->
                    HostDecodedResponse(
                        exchange,
                        HostResponseEvidence.Decoded(HostResponseDecodeOutcome.RECEIVED),
                    )
                is HostExchange.Semantic ->
                    HostDecodedResponse(
                        exchange,
                        HostResponseEvidence.Decoded(HostResponseDecodeOutcome.SEMANTIC),
                    )
                is HostExchange.HostRejected ->
                    HostDecodedResponse(
                        exchange,
                        HostResponseEvidence.Decoded(HostResponseDecodeOutcome.HOST_REJECTED),
                    )
            }
    }
}
