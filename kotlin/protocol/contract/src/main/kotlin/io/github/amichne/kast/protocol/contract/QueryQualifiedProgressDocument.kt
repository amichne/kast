package io.github.amichne.kast.protocol.contract

import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable

/** Admitted producer progress resumes; retained-output fitting can require an increased allowance. */
@Serializable
enum class ReadResumeActionDocument {
    RESUME,
    INCREASE_EXECUTION_BUDGET,
}

/** Qualified completion is closed evidence, carried only by the qualification owner. */
@Serializable
sealed interface QueryQualifiedProgressDocument {
    @Serializable
    @SerialName("RESUMABLE")
    data class Resumable(
        val checkpoint: QueryCheckpointDocument,
        @SerialName("next_action") val nextAction: ReadResumeActionDocument,
    ) : QueryQualifiedProgressDocument

    @Serializable
    @SerialName("TERMINAL_INCOMPLETE")
    data class TerminalIncomplete(val reason: QueryTerminalReasonDocument) : QueryQualifiedProgressDocument

    /** Useful proven prefix, with original coverage retained and no usable retained successor. */
    @Serializable
    @SerialName("RETENTION_UNAVAILABLE")
    data class RetentionUnavailable(val upstream: QueryPreparedCoverageDocument) : QueryQualifiedProgressDocument
}

/** Retained output permits draining proven facts; it cannot establish upstream resumability. */
@Serializable
sealed interface QueryCheckpointDocument {
    val token: QueryExecutionContinuation

    @Serializable
    @SerialName("UPSTREAM")
    data class Upstream(override val token: QueryExecutionContinuation.Pipeline) : QueryCheckpointDocument

    @Serializable
    @SerialName("RETAINED_OUTPUT")
    data class RetainedOutput(
        override val token: QueryExecutionContinuation.Output,
        val upstream: QueryPreparedCoverageDocument,
    ) : QueryCheckpointDocument
}

/** Immutable projection of the original canonical outcome retained with an encoded suffix. */
@Serializable
sealed interface QueryPreparedCoverageDocument {
    @Serializable @SerialName("COMPLETE") data object Complete : QueryPreparedCoverageDocument

    @Serializable @SerialName("RESUMABLE") data object Resumable : QueryPreparedCoverageDocument

    @Serializable
    @SerialName("TERMINAL_INCOMPLETE")
    data class TerminalIncomplete(val reason: QueryTerminalReasonDocument) : QueryPreparedCoverageDocument
}

/** Compatibility projections are derived; no result payload may independently supply these fields. */
val QueryQualifiedProgressDocument.continuationToken: QueryExecutionContinuation?
    get() =
        when (this) {
            is QueryQualifiedProgressDocument.Resumable -> checkpoint.token
            is QueryQualifiedProgressDocument.TerminalIncomplete,
            is QueryQualifiedProgressDocument.RetentionUnavailable -> null
        }

val QueryQualifiedProgressDocument.terminalReason: QueryTerminalReasonDocument?
    get() =
        when (this) {
            is QueryQualifiedProgressDocument.Resumable -> null
            is QueryQualifiedProgressDocument.TerminalIncomplete -> reason
            is QueryQualifiedProgressDocument.RetentionUnavailable ->
                QueryTerminalReasonDocument.CHECKPOINT_CAPACITY_EXCEEDED
        }
