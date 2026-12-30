package io.github.amichne.kast.runtime.hosted

import io.github.amichne.kast.kernel.OperationOutcome
import io.github.amichne.kast.kernel.ReadLimitParameter
import io.github.amichne.kast.kernel.ReadLimits
import io.github.amichne.kast.kernel.Refinement
import io.github.amichne.kast.kernel.ReturnedByteLimit
import io.github.amichne.kast.protocol.contract.CanonicalOperation
import io.github.amichne.kast.protocol.contract.ExecutionBudgetPresence
import io.github.amichne.kast.protocol.contract.ModelInputRevision
import io.github.amichne.kast.protocol.contract.OperationQualification
import io.github.amichne.kast.protocol.contract.OperationRejection
import io.github.amichne.kast.protocol.contract.OperationRequest
import io.github.amichne.kast.protocol.contract.OperationResult
import io.github.amichne.kast.protocol.wire.OperationWireBinding
import io.github.amichne.kast.protocol.wire.WireEncoding
import io.github.amichne.kast.workspace.intellij.read.hosted.HostedEvaluationOutcome
import io.github.amichne.kast.workspace.intellij.read.hosted.HostedQueryFailure
import io.github.amichne.kast.workspace.intellij.read.hosted.HostedQueryResult
import io.github.amichne.kast.workspace.intellij.read.hosted.HostedQueryStage
import io.github.amichne.kast.workspace.intellij.read.hosted.HostedQueryWire
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json

private val HOSTED_RESPONSE_JSON = Json { encodeDefaults = true }

@Serializable
private data class HostedModelRefreshDocument(
    @SerialName("model_inputs") val needs: ModelInputRevision,
    val type: String = "MODEL_REFRESH_REQUIRED",
)

internal enum class HostedCanonicalPresentation {
    FULL,
    HEADER_ONLY,
}

/** An encoded response retains its original outcome until the connection has finished writing. */
internal sealed interface HostedResponse {
    val document: String
    val outcome: HostedEvaluationOutcome

    class Completed internal constructor(override val document: String) : HostedResponse {
        override val outcome = HostedEvaluationOutcome.COMPLETE
    }

    class Rejected(
        val failure: HostedEndpointFailure,
        val executionBudget: ExecutionBudgetPresence = ExecutionBudgetPresence.Absent,
    ) : HostedResponse {
        override val document = HostedRequests.rejected(failure, executionBudget)
        override val outcome = HostedEvaluationOutcome.REJECTED
    }

    /** The imported model misses the first [needs] changes of its inputs. A repeat after an import names them. */
    class ModelRefreshRequired(needs: ModelInputRevision) : HostedResponse {
        override val document = HOSTED_RESPONSE_JSON.encodeToString(HostedModelRefreshDocument(needs))
        override val outcome = HostedEvaluationOutcome.REJECTED
    }

    class ChangeRejected(val failure: HostedChangeFailure) : HostedResponse {
        override val document = HOSTED_RESPONSE_JSON.encodeToString(HostedChangeRejectionDocument(failure))
        override val outcome = HostedEvaluationOutcome.REJECTED
    }

    class ReadRejected(
        val failure: HostedQueryFailure,
        val stage: HostedQueryStage,
        val executionBudget: ExecutionBudgetPresence = ExecutionBudgetPresence.Absent,
    ) : HostedResponse {
        override val document = HostedQueryWire.encode(HostedQueryResult.Rejected(failure, stage, executionBudget))
        override val outcome = HostedEvaluationOutcome.REJECTED
    }

    class Canonical<Result : OperationResult, Qualification : OperationQualification, Rejection : OperationRejection>
    private constructor(
        val operation: CanonicalOperation,
        val semantic: OperationOutcome<Result, Qualification, Rejection>,
        override val document: String,
        val presentation: HostedCanonicalPresentation = HostedCanonicalPresentation.FULL,
    ) : HostedResponse {
        override val outcome =
            when (semantic) {
                is OperationOutcome.Complete -> HostedEvaluationOutcome.COMPLETE
                is OperationOutcome.Qualified -> HostedEvaluationOutcome.PARTIAL
                is OperationOutcome.Rejected -> HostedEvaluationOutcome.REJECTED
            }

        companion object {
            fun queryPresentation(
                semantic: HostedQueryOutcome,
                limits: ReadLimits,
                maximumBytes: ReturnedByteLimit,
                detail: io.github.amichne.kast.protocol.contract.QueryEntryDetailDocument? = null,
                deferred: io.github.amichne.kast.protocol.contract.QueryDeferredDetailDocument? = null,
            ): HostedResponse {
                if (maximumBytes.value < io.github.amichne.kast.protocol.contract.PUBLIC_QUERY_OUTPUT_MINIMUM_BYTES)
                    return Oversized(CanonicalOperation.QUERY_RUN, semantic)
                val header =
                    io.github.amichne.kast.protocol.wire.presentation.QueryPresentationHeaderDocument.from(
                        semantic,
                        detail,
                    )
                val factory =
                    io.github.amichne.kast.protocol.wire.presentation.CanonicalJsonDocument.generated(
                        io.github.amichne.kast.protocol.wire.presentation.QueryPresentationHeaderDocument.serializer()
                    )
                val limit = minOf(limits[ReadLimitParameter.HOST_RESPONSE_BYTES].value.toLong(), maximumBytes.value)
                fun encode(
                    value: io.github.amichne.kast.protocol.wire.presentation.QueryPresentationHeaderDocument
                ): HostedResponse {
                    val document = factory.create(value).value
                    return if (document.toByteArray(Charsets.UTF_8).size <= limit)
                        Canonical(
                            CanonicalOperation.QUERY_RUN,
                            semantic,
                            document,
                            HostedCanonicalPresentation.HEADER_ONLY,
                        )
                    else Oversized(CanonicalOperation.QUERY_RUN, semantic)
                }
                if (deferred != null) {
                    val withEntry = encode(header.withDeferredEntry(deferred))
                    if (withEntry !is Oversized) return withEntry
                }
                return encode(header)
            }

            fun <
                Request : OperationRequest,
                Result : OperationResult,
                Qualification : OperationQualification,
                Rejection : OperationRejection,
            > encode(
                binding: OperationWireBinding<Request, Result, Qualification, Rejection>,
                semantic: OperationOutcome<Result, Qualification, Rejection>,
                limits: ReadLimits,
                maximumBytes: ReturnedByteLimit =
                    (ReturnedByteLimit.parse(limits[ReadLimitParameter.HOST_RESPONSE_BYTES].value.toLong())
                            as Refinement.Refined)
                        .value,
            ): HostedResponse =
                when (val encoded = binding.encodeOutcome(semantic)) {
                    is WireEncoding.Rejected -> EncodingRejected(binding.operation, semantic, encoded.failure)
                    is WireEncoding.Encoded ->
                        if (
                            encoded.document.toByteArray(Charsets.UTF_8).size >
                                minOf(limits[ReadLimitParameter.HOST_RESPONSE_BYTES].value.toLong(), maximumBytes.value)
                        ) {
                            Oversized(binding.operation, semantic)
                        } else Canonical(binding.operation, semantic, encoded.document)
                }
        }
    }

    class Oversized(
        val operation: CanonicalOperation,
        val semantic: OperationOutcome<OperationResult, OperationQualification, OperationRejection>,
        val executionBudget: ExecutionBudgetPresence = ExecutionBudgetPresence.Absent,
    ) : HostedResponse {
        override val document = HostedRequests.rejected(HostedEndpointFailure.RESULT_TOO_LARGE, executionBudget)
        override val outcome = HostedEvaluationOutcome.REJECTED
    }

    class EncodingRejected
    internal constructor(
        val operation: CanonicalOperation,
        val semantic: OperationOutcome<OperationResult, OperationQualification, OperationRejection>,
        val failure: io.github.amichne.kast.protocol.wire.WireFailure,
        val executionBudget: ExecutionBudgetPresence = ExecutionBudgetPresence.Absent,
    ) : HostedResponse {
        override val document = HostedRequests.rejected(HostedEndpointFailure.RESPONSE_REJECTED, executionBudget)
        override val outcome = HostedEvaluationOutcome.REJECTED
    }
}
