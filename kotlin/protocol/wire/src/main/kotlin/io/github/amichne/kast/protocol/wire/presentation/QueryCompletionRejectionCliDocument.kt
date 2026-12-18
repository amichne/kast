@file:OptIn(kotlinx.serialization.ExperimentalSerializationApi::class)

package io.github.amichne.kast.protocol.wire.presentation

import io.github.amichne.kast.protocol.contract.ImpactWitnessSectionDocument
import io.github.amichne.kast.protocol.contract.MAX_PROTOCOL_ITEMS
import io.github.amichne.kast.protocol.contract.ProtocolCollectionConstraint
import io.github.amichne.kast.protocol.contract.ProtocolOffset
import io.github.amichne.kast.protocol.contract.ProtocolText
import io.github.amichne.kast.protocol.contract.QueryCompletionCauseDocument
import io.github.amichne.kast.protocol.contract.QueryCompletionCoverageDocument
import io.github.amichne.kast.protocol.contract.QueryCompletionEvidenceDocument
import io.github.amichne.kast.protocol.contract.QueryCompletionPolicyProgressDocument
import io.github.amichne.kast.protocol.contract.QueryCompletionRetentionFailure
import io.github.amichne.kast.protocol.contract.QueryEvidenceSummaryState
import io.github.amichne.kast.protocol.contract.QueryFromDocument
import io.github.amichne.kast.protocol.contract.QueryInvocationStop
import io.github.amichne.kast.protocol.contract.QueryMatchDocument
import io.github.amichne.kast.protocol.contract.QueryOriginalFailureDocument
import io.github.amichne.kast.protocol.contract.QueryOutputDocument
import io.github.amichne.kast.protocol.contract.QueryQuestionDocument
import io.github.amichne.kast.protocol.contract.QueryResultCursor
import io.github.amichne.kast.protocol.contract.QueryResultItemDocument
import io.github.amichne.kast.protocol.contract.QueryResultReference
import io.github.amichne.kast.protocol.contract.QueryRunRejection
import io.github.amichne.kast.protocol.contract.QueryStaticModelDocument
import io.github.amichne.kast.protocol.contract.QuerySymbolFieldDocument
import io.github.amichne.kast.protocol.contract.SymbolDiscoveryMatchDocument
import kotlinx.serialization.EncodeDefault
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable

@Serializable
internal data class QueryCompletionRejectionCliDocument(
    val header: QueryCompletionHeaderCliDocument,
    val model: QueryStaticModelDocument,
    val cause: QueryCompletionCauseDocument,
    val originalCoverage: QueryCompletionCoverageDocument,
    val stop: QueryInvocationStop,
    val evidence: QueryCompletionEvidenceCliDocument,
    @EncodeDefault(EncodeDefault.Mode.ALWAYS)
    val policyProgress: QueryCompletionPolicyProgressDocument = QueryCompletionPolicyProgressDocument.EvidenceOnly,
    @EncodeDefault(EncodeDefault.Mode.NEVER) val originalFailure: QueryOriginalFailureDocument? = null,
    @EncodeDefault(EncodeDefault.Mode.NEVER)
    val diagnosticReadId: io.github.amichne.kast.protocol.contract.QueryDiagnosticReadIdentity? = null,
    @EncodeDefault(EncodeDefault.Mode.NEVER) val proofDependency: QueryCompletionProofDependencyCliDocument? = null,
) {
    @EncodeDefault(EncodeDefault.Mode.ALWAYS)
    val explanation: String = completionExplanation(cause, stop, destinationScoped = proofDependency != null)
}

/** Coverage of the original enumeration. It never states that the answer is complete. */
@Serializable
internal enum class QueryCompletionHeaderCoverage {
    COMPLETE,
    PARTIAL,
}

/** An unproven answer never proves that a row is absent. */
@Serializable
internal enum class QueryCompletionAbsence {
    NOT_PROVEN
}

/** How many confirmed rows a caller can read from this rejection. */
@Serializable
internal sealed interface QueryConfirmedRowsCliDocument {
    @Serializable @SerialName("RETAINED") data class Retained(val count: Long) : QueryConfirmedRowsCliDocument

    /** Kast kept no rows, so it reports no count. */
    @Serializable @SerialName("NOT_RETAINED") data object NotRetained : QueryConfirmedRowsCliDocument

    /** Kast stopped before the read, so no row was read. */
    @Serializable @SerialName("NOT_READ") data object NotRead : QueryConfirmedRowsCliDocument
}

/**
 * The short header of an unproven answer: where it stopped, its coverage, its confirmed rows, and what it does not
 * prove.
 */
@Serializable
internal data class QueryCompletionHeaderCliDocument(
    val stop: QueryInvocationStop,
    val coverage: QueryCompletionHeaderCoverage,
    val confirmedRows: QueryConfirmedRowsCliDocument,
) {
    @EncodeDefault(EncodeDefault.Mode.ALWAYS) val absence: QueryCompletionAbsence = QueryCompletionAbsence.NOT_PROVEN

    @EncodeDefault(EncodeDefault.Mode.ALWAYS)
    val text: String =
        "Stopped: $stop. Coverage: $coverage. " +
            when (confirmedRows) {
                is QueryConfirmedRowsCliDocument.Retained -> "Confirmed rows: ${confirmedRows.count}."
                QueryConfirmedRowsCliDocument.NotRetained -> "Confirmed rows: none retained."
                QueryConfirmedRowsCliDocument.NotRead -> "Confirmed rows: not read."
            } +
            " Absence is not proven."
}

private fun QueryRunRejection.CompletionUnproven.header() =
    QueryCompletionHeaderCliDocument(
        stop,
        when (originalCoverage) {
            QueryCompletionCoverageDocument.Complete -> QueryCompletionHeaderCoverage.COMPLETE
            is QueryCompletionCoverageDocument.Qualified -> QueryCompletionHeaderCoverage.PARTIAL
        },
        when (val retained = evidence) {
            is QueryCompletionEvidenceDocument.Retained ->
                QueryConfirmedRowsCliDocument.Retained(retained.confirmedRows.value.toLong())
            is QueryCompletionEvidenceDocument.Unavailable -> QueryConfirmedRowsCliDocument.NotRetained
            is QueryCompletionEvidenceDocument.Refused -> QueryConfirmedRowsCliDocument.NotRead
        },
    )

@Serializable
internal sealed interface QueryCompletionEvidenceCliDocument {
    @Serializable
    @SerialName("RETAINED")
    data class Retained(
        val result: QueryResultReference,
        @ProtocolCollectionConstraint(maximumItems = MAX_PROTOCOL_ITEMS) val preview: List<QueryResultItemCliDocument>,
        val confirmedRows: ProtocolOffset,
        val question: QueryQuestionDocument,
        val nextQuery: QueryCompletionPublicReadQuery,
        @EncodeDefault(EncodeDefault.Mode.NEVER) val seedQuery: QueryCompletionPublicSeedQuery? = null,
        @EncodeDefault(EncodeDefault.Mode.ALWAYS)
        @SerialName("original_evidence_summary_state")
        val originalEvidenceSummary: QueryEvidenceSummaryState = QueryEvidenceSummaryState.Uncaptured,
    ) : QueryCompletionEvidenceCliDocument {
        @EncodeDefault(EncodeDefault.Mode.ALWAYS)
        val instruction: String =
            "Retained output is available. Use nextQuery to read it without another semantic read. Report these rows as an incomplete answer. Inspect omission_samples in the original evidence summary for where rows can be missing."
    }

    @Serializable
    @SerialName("UNAVAILABLE")
    data class Unavailable(
        val cause: QueryCompletionRetentionFailure,
        @EncodeDefault(EncodeDefault.Mode.ALWAYS)
        @SerialName("original_evidence_summary_state")
        val originalEvidenceSummary: QueryEvidenceSummaryState = QueryEvidenceSummaryState.Uncaptured,
    ) : QueryCompletionEvidenceCliDocument {
        @EncodeDefault(EncodeDefault.Mode.ALWAYS)
        val instruction: String =
            "No retained result is available. Inspect cause and the original coverage before you select a new query. Do not retry the same request automatically."
    }

    @Serializable
    @SerialName("REFUSED")
    data class Refused(
        @ProtocolCollectionConstraint(minimumItems = 1, maximumItems = MAX_PROTOCOL_ITEMS)
        val omissions: List<QueryRelationOmissionCliDocument>,
        @EncodeDefault(EncodeDefault.Mode.ALWAYS)
        @SerialName("original_evidence_summary_state")
        val originalEvidenceSummary: QueryEvidenceSummaryState = QueryEvidenceSummaryState.Uncaptured,
    ) : QueryCompletionEvidenceCliDocument {
        /** The change that turns this request into its next step. Every other field of the request stays the same. */
        @EncodeDefault(EncodeDefault.Mode.ALWAYS)
        val rerunWith: QueryCompletionRerunCliDocument = QueryCompletionRerunCliDocument()

        @EncodeDefault(EncodeDefault.Mode.ALWAYS)
        val instruction: String =
            "Kast stopped before the read, because the answer cannot be complete. " +
                "The omissions name each gap and its cause. To read the confirmed rows, send the same request " +
                "again with acceptedCompleteness set to PARTIAL. Report those rows as a partial answer: " +
                "they never prove that a use is absent."
    }
}

/** Explain the failed proof without changing coverage, evidence, or recovery authority. */
private fun completionExplanation(
    cause: QueryCompletionCauseDocument,
    stop: QueryInvocationStop,
    destinationScoped: Boolean,
): String =
    when (cause) {
        QueryCompletionCauseDocument.IncompleteExecution ->
            when (stop) {
                QueryInvocationStop.TIME_LIMIT -> "The query reached its time limit before completion."
                QueryInvocationStop.WORK_LIMIT -> "The query reached its work limit before completion."
                QueryInvocationStop.RETAINED_BYTES_LIMIT -> "The query reached its retention limit before completion."
                QueryInvocationStop.RETENTION_FAILED -> "The query did not retain its complete output."
                QueryInvocationStop.BUDGET_INCREASE_REQUIRED ->
                    "The query needs a larger execution grant to establish completion."
                QueryInvocationStop.CANCELLED -> "The query stopped after cancellation."
                QueryInvocationStop.INVALID_STATE,
                QueryInvocationStop.NON_ADVANCING -> "The query did not continue from its execution state."
                QueryInvocationStop.COMPLETED,
                QueryInvocationStop.TERMINAL_INCOMPLETE ->
                    "The query did not establish every requested relationship. Inspect the original limitations and omissions."
            }
        QueryCompletionCauseDocument.ItemFailure ->
            "At least one query item failed. Other retained items keep their original evidence."
        QueryCompletionCauseDocument.OmittedEvidence ->
            "The query omitted evidence that the complete verdict needs. Inspect the omission reasons."
        is QueryCompletionCauseDocument.CallbackGraphUnproven ->
            CALLBACK_EXPLANATION + if (destinationScoped) SCOPED_CALLBACK_EXPLANATION else ""
        is QueryCompletionCauseDocument.InvestigationUnproven ->
            "The value investigation has an unresolved proof obligation. Inspect investigationFailure before you change resource limits."
        is QueryCompletionCauseDocument.RetentionUnavailable -> "The query did not retain its output."
    } + " This does not establish that the requested data is absent."

private const val CALLBACK_EXPLANATION =
    "The callback graph has an unresolved proof obligation, so calls inside stored lambdas have no proven caller." +
        " Inspect graphFailure before you change resource limits." +
        " A seedQuery, if present, finds every source use of the same symbols without naming a caller."

/** Why a callback outside the destination scope still decides caller attribution inside it. */
private const val SCOPED_CALLBACK_EXPLANATION =
    " The destination scope limits which callers are reported, not which callbacks the proof needs." +
        " A stored lambda outside destination can be invoked by a declaration inside it," +
        " and that declaration would then be a caller." +
        " proofDependency names that callback. The seedQuery keeps the same destination scope."

/** Copyable query_symbols arguments, encoded from retained result identity and its original output. */
@Serializable data class QueryCompletionPublicReadQuery(val request: QueryCompletionPublicReadRequest)

@Serializable
enum class QueryCompletionPublicReadAction {
    READ_RESULT
}

@Serializable
@ConsistentCopyVisibility
data class QueryCompletionPublicReadRequest
private constructor(
    val result: QueryResultReference,
    val output: QueryCompletionPublicReadOutput,
    @EncodeDefault(EncodeDefault.Mode.ALWAYS)
    val type: QueryCompletionPublicReadAction = QueryCompletionPublicReadAction.READ_RESULT,
    @EncodeDefault(EncodeDefault.Mode.NEVER) val cursor: QueryResultCursor? = null,
    @EncodeDefault(EncodeDefault.Mode.NEVER)
    @SerialName("evidence_cursor")
    val evidenceCursor: io.github.amichne.kast.protocol.contract.QueryEvidenceCursor? = null,
    @EncodeDefault(EncodeDefault.Mode.NEVER)
    val detail: io.github.amichne.kast.protocol.contract.QueryEntryDetailSelectorDocument? = null,
) {
    companion object {
        fun rows(
            result: QueryResultReference,
            output: QueryCompletionPublicReadOutput,
            cursor: QueryResultCursor = QueryResultCursor.Start,
            evidenceCursor: io.github.amichne.kast.protocol.contract.QueryEvidenceCursor? = null,
        ) = QueryCompletionPublicReadRequest(result, output, cursor = cursor, evidenceCursor = evidenceCursor)

        fun detail(
            result: QueryResultReference,
            output: QueryCompletionPublicReadOutput,
            selector: io.github.amichne.kast.protocol.contract.QueryEntryDetailSelectorDocument,
        ) = QueryCompletionPublicReadRequest(result, output, detail = selector)
    }
}

@Serializable
enum class QueryCompletionPublicSymbolField {
    NAME,
    LOCATION,
    SIGNATURE,
    SOURCE,
}

@Serializable
sealed interface QueryCompletionPublicReadOutput {
    @Serializable
    @SerialName("SYMBOLS")
    data class Symbols(
        @ProtocolCollectionConstraint(maximumItems = 4, uniqueItems = true)
        val fields: List<QueryCompletionPublicSymbolField>
    ) : QueryCompletionPublicReadOutput

    @Serializable @SerialName("OCCURRENCES") data object Occurrences : QueryCompletionPublicReadOutput

    @Serializable @SerialName("TRAVERSAL_RECORDS") data object TraversalRecords : QueryCompletionPublicReadOutput

    @Serializable @SerialName("BINDING_ROWS") data object BindingRows : QueryCompletionPublicReadOutput

    @Serializable @SerialName("VALUE_PATHS") data object ValuePaths : QueryCompletionPublicReadOutput

    @Serializable
    @SerialName("IMPACT_WITNESS")
    data class ImpactWitness(val section: ImpactWitnessSectionDocument) : QueryCompletionPublicReadOutput
}

internal fun QueryRunRejection.CompletionUnproven.toCompletionCli() =
    QueryCompletionRejectionCliDocument(
        header(),
        model,
        cause,
        originalCoverage,
        stop,
        when (val retained = evidence) {
            is QueryCompletionEvidenceDocument.Retained ->
                QueryCompletionEvidenceCliDocument.Retained(
                    retained.result,
                    retained.preview.values.map { it.toCliDocument() },
                    retained.confirmedRows,
                    retained.question,
                    QueryCompletionPublicReadQuery(
                        QueryCompletionPublicReadRequest.rows(
                            retained.result,
                            retained.question.output.toCompletionPublicOutput(),
                        )
                    ),
                    completionSeedQuery(retained) ?: completionSourceUseQuery(cause, retained.question),
                    retained.originalEvidenceSummary,
                )
            is QueryCompletionEvidenceDocument.Unavailable ->
                QueryCompletionEvidenceCliDocument.Unavailable(retained.cause, retained.originalEvidenceSummary)
            is QueryCompletionEvidenceDocument.Refused ->
                QueryCompletionEvidenceCliDocument.Refused(
                    retained.omissions.values.map { it.toCliDocument() },
                    retained.originalEvidenceSummary,
                )
        },
        policyProgress,
        originalFailure,
        diagnosticReadId,
        completionProofDependency(cause, (evidence as? QueryCompletionEvidenceDocument.Retained)?.question),
    )

fun QueryOutputDocument.toCompletionPublicOutput(): QueryCompletionPublicReadOutput =
    when (this) {
        is QueryOutputDocument.Symbols ->
            QueryCompletionPublicReadOutput.Symbols(
                fields.values.map {
                    when (it) {
                        QuerySymbolFieldDocument.NAME -> QueryCompletionPublicSymbolField.NAME
                        QuerySymbolFieldDocument.LOCATION -> QueryCompletionPublicSymbolField.LOCATION
                        QuerySymbolFieldDocument.SIGNATURE -> QueryCompletionPublicSymbolField.SIGNATURE
                        QuerySymbolFieldDocument.SOURCE -> QueryCompletionPublicSymbolField.SOURCE
                    }
                }
            )
        QueryOutputDocument.Occurrences -> QueryCompletionPublicReadOutput.Occurrences
        QueryOutputDocument.TraversalRecords -> QueryCompletionPublicReadOutput.TraversalRecords
        QueryOutputDocument.BindingRows -> QueryCompletionPublicReadOutput.BindingRows
        QueryOutputDocument.ValuePaths -> QueryCompletionPublicReadOutput.ValuePaths
        is QueryOutputDocument.ImpactWitness -> QueryCompletionPublicReadOutput.ImpactWitness(section)
    }

@Serializable internal data class QueryCompletionPublicSeedQuery(val request: QueryCompletionPublicSeedRequest)

@Serializable
internal enum class QueryCompletionPublicSeedAction {
    RUN
}

@Serializable
internal enum class QueryCompletionPublicSeedSourceKind {
    SYMBOL_REFS
}

@Serializable
internal data class QueryCompletionPublicSeedSource(
    @ProtocolCollectionConstraint(minimumItems = 1, maximumItems = MAX_PROTOCOL_ITEMS)
    val symbolRefs: List<ProtocolText>,
    @EncodeDefault(EncodeDefault.Mode.ALWAYS)
    val type: QueryCompletionPublicSeedSourceKind = QueryCompletionPublicSeedSourceKind.SYMBOL_REFS,
)

@Serializable
internal data class QueryCompletionPublicSeedRequest(
    val source: QueryCompletionPublicSeedSource,
    val terminalStep: QueryCompletionPublicSeedTerminal,
    @EncodeDefault(EncodeDefault.Mode.NEVER)
    @ProtocolCollectionConstraint(minimumItems = 1, maximumItems = 1)
    val steps: List<QueryCompletionPublicSourceUseStep>? = null,
    @EncodeDefault(EncodeDefault.Mode.ALWAYS)
    val type: QueryCompletionPublicSeedAction = QueryCompletionPublicSeedAction.RUN,
)

@Serializable
internal enum class QueryCompletionPublicSeedTerminalKind {
    EMIT
}

@Serializable
internal data class QueryCompletionPublicSeedTerminal(
    val output: QueryCompletionPublicReadOutput,
    @EncodeDefault(EncodeDefault.Mode.ALWAYS)
    val type: QueryCompletionPublicSeedTerminalKind = QueryCompletionPublicSeedTerminalKind.EMIT,
)

/** An exact seed is a separate, smaller question, never a replacement for original discovery coverage. */
private fun completionSeedQuery(retained: QueryCompletionEvidenceDocument.Retained): QueryCompletionPublicSeedQuery? {
    val source = retained.question.from as? QueryFromDocument.Symbols ?: return null
    val match = source.match as? QueryMatchDocument.Name ?: return null
    if (match.matching != SymbolDiscoveryMatchDocument.EXACT_NAME || retained.question.steps.values.isNotEmpty())
        return null
    val output = retained.question.output as? QueryOutputDocument.Symbols ?: return null
    val row =
        retained.preview.values.firstOrNull { it is QueryResultItemDocument.ExactSymbol }
            as? QueryResultItemDocument.ExactSymbol ?: return null
    return QueryCompletionPublicSeedQuery(
        QueryCompletionPublicSeedRequest(
            QueryCompletionPublicSeedSource(listOf(row.ref.token)),
            QueryCompletionPublicSeedTerminal(output.toCompletionPublicOutput()),
        )
    )
}
