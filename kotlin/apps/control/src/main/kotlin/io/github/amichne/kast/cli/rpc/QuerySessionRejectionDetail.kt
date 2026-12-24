package io.github.amichne.kast.cli.rpc

import io.github.amichne.kast.coordinator.query.PublicToolInputFailure
import io.github.amichne.kast.coordinator.query.PublicToolParameter
import io.github.amichne.kast.coordinator.query.PublicToolRule
import io.github.amichne.kast.protocol.contract.PUBLIC_QUERY_OUTPUT_MINIMUM_BYTES
import io.github.amichne.kast.protocol.contract.QueryExecutionContinuation
import io.github.amichne.kast.protocol.contract.QueryResultReference
import io.github.amichne.kast.protocol.contract.SourceReadAnchorDocumentFailure
import kotlinx.serialization.Required
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable

/** Shared tool rejection detail; the semantic owner decides source freshness. */
@Serializable
internal sealed interface QuerySessionRejectionDetail {
    @Serializable
    @SerialName("OUTPUT_ALLOWANCE_REJECTED")
    data class OutputAllowance(
        @Required @SerialName("minimum_bytes") val minimumBytes: Long = PUBLIC_QUERY_OUTPUT_MINIMUM_BYTES
    ) : QuerySessionRejectionDetail

    @Serializable
    @SerialName("DETAIL_SELECTOR_REJECTED")
    data class DetailSelector(val rule: PublicToolRule) : QuerySessionRejectionDetail

    @Serializable
    @SerialName("NEW_RUN_REQUIRES_NEW_SESSION")
    data class NewRun
    private constructor(
        @Required
        @SerialName("next_action")
        val nextAction: QuerySessionRecoveryAction = QuerySessionRecoveryAction.START_NEW_QUERY_SESSION
    ) : QuerySessionRejectionDetail {
        companion object {
            val value = NewRun()
        }
    }

    @Serializable
    @SerialName("SOURCE_READ_REQUIRES_NEW_SESSION")
    data class SourceRead
    private constructor(
        @Required
        @SerialName("next_action")
        val nextAction: QuerySessionRecoveryAction = QuerySessionRecoveryAction.START_NEW_QUERY_SESSION
    ) : QuerySessionRejectionDetail {
        companion object {
            val value = SourceRead()
        }
    }

    @Serializable
    @SerialName("RESULT_NOT_ISSUED_BY_PRECEDING_REPLY")
    data class ResultNotIssued(
        @SerialName("expected_result") val expected: QueryResultReference?,
        @SerialName("requested_result") val requested: QueryResultReference,
    ) : QuerySessionRejectionDetail {
        @Required
        @SerialName("next_action")
        val nextAction: QuerySessionRecoveryAction = QuerySessionRecoveryAction.START_NEW_QUERY_SESSION
    }

    @Serializable
    @SerialName("CONTINUATION_NOT_ISSUED_BY_PRECEDING_REPLY")
    data class ContinuationNotIssued(
        @SerialName("expected_continuation") val expected: QueryExecutionContinuation.Output?,
        @SerialName("requested_continuation") val requested: QueryExecutionContinuation,
    ) : QuerySessionRejectionDetail {
        @Required
        @SerialName("next_action")
        val nextAction: QuerySessionRecoveryAction = QuerySessionRecoveryAction.START_NEW_QUERY_SESSION
    }

    @Serializable
    @SerialName("SOURCE_ANCHOR_REJECTED")
    data class SourceAnchor(val cause: SourceReadAnchorDocumentFailure) : QuerySessionRejectionDetail {
        @Required
        @SerialName("next_action")
        val nextAction: SourceAnchorRecoveryAction = SourceAnchorRecoveryAction.USE_ISSUED_CANDIDATE_SELECTOR
    }
}

/** One projection for every RPC reply. Absence retains the legacy coarse rejection shape. */
internal fun publicToolInputRejectionDetail(failure: PublicToolInputFailure): QuerySessionRejectionDetail? =
    when (failure) {
        is PublicToolInputFailure.Parameter ->
            when {
                failure.parameter == PublicToolParameter.EXECUTION_BUDGET_MAX_RETURNED_BYTES &&
                    failure.rule == PublicToolRule.OUTPUT_CONTROL_ALLOWANCE ->
                    QuerySessionRejectionDetail.OutputAllowance()
                failure.parameter == PublicToolParameter.DETAIL_RESULT &&
                    failure.rule == PublicToolRule.SAME_RETAINED_RESULT ->
                    QuerySessionRejectionDetail.DetailSelector(failure.rule)
                failure.parameter == PublicToolParameter.DETAIL_KIND &&
                    failure.rule == PublicToolRule.DETAIL_TARGET_KIND ->
                    QuerySessionRejectionDetail.DetailSelector(failure.rule)
                failure.parameter == PublicToolParameter.DETAIL_CURSOR &&
                    failure.rule == PublicToolRule.DETAIL_CURSOR_CONTROL ->
                    QuerySessionRejectionDetail.DetailSelector(failure.rule)
                else -> null
            }
        is PublicToolInputFailure.SourceAnchor,
        PublicToolInputFailure.SchemaMismatch,
        PublicToolInputFailure.SchemaRejected,
        PublicToolInputFailure.SyntaxRejected -> null
    }

@Serializable
internal enum class QuerySessionRecoveryAction {
    START_NEW_QUERY_SESSION
}

@Serializable
internal enum class SourceAnchorRecoveryAction {
    USE_ISSUED_CANDIDATE_SELECTOR
}
