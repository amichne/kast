package io.github.amichne.kast.cli.publicshell

import io.github.amichne.kast.protocol.contract.CompletenessGap
import io.github.amichne.kast.protocol.contract.QueryCompletionUnprovenReason
import io.github.amichne.kast.protocol.contract.QueryEvidenceWindowDocument
import io.github.amichne.kast.protocol.contract.QueryOriginalEvidenceSummaryDocument
import io.github.amichne.kast.protocol.contract.QueryProofModelDocument
import io.github.amichne.kast.protocol.contract.QueryResultCursor
import io.github.amichne.kast.protocol.contract.QueryResultRetention
import io.github.amichne.kast.protocol.contract.QueryRowWindowDocument
import io.github.amichne.kast.protocol.contract.QueryUnreadableLibraryDocument
import io.github.amichne.kast.protocol.contract.RelationReferenceContextDocument
import io.github.amichne.kast.protocol.contract.canonicalGaps
import io.github.amichne.kast.protocol.contract.pageGaps
import kotlinx.serialization.EncodeDefault
import kotlinx.serialization.ExperimentalSerializationApi
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json

/**
 * The fields of one complete `--output occurrences` page that the sites command reads. The page is a published CLI
 * document, so other fields are ignored here; each field read decodes as its contract type and fails closed.
 */
@Serializable
internal data class SitesPageDocument<Row>(
    val status: SitesPageStatus,
    val items: List<Row>,
    val retention: QueryResultRetention,
    @SerialName("row_window") val rowWindow: QueryRowWindowDocument? = null,
    @SerialName("next_cursor") val nextCursor: QueryResultCursor? = null,
    val coverage: SitesCoverageDocument,
    @SerialName("original_evidence_summary") val evidenceSummary: QueryOriginalEvidenceSummaryDocument?,
    val question: SitesQuestionDocument,
    @SerialName("evidence_window") val evidenceWindow: QueryEvidenceWindowDocument? = null,
    @SerialName("deferred_evidence") val deferredEvidence: List<SitesDeferredEntryDocument> = emptyList(),
    /** The live basis that the page states once for its rows, when it reads live evidence. */
    val live: io.github.amichne.kast.protocol.wire.presentation.LiveReadCliEvidence? = null,
    /** How to read the rows. A partial page whose completion Kast did not prove names the cause. */
    val interpretation: SitesInterpretationDocument = SitesInterpretationDocument.QueryResult,
)

/** How a page asks its rows to be read. Only the cause of an unproven completion is read here. */
@Serializable
internal sealed interface SitesInterpretationDocument {
    @Serializable @SerialName("QUERY_RESULT") data object QueryResult : SitesInterpretationDocument

    @Serializable @SerialName("SOURCE_RELATIONSHIPS") data object SourceRelationships : SitesInterpretationDocument

    /** Kast did not prove the completion: the rows are confirmed, and [cause] says why the rest is open. */
    @Serializable
    @SerialName("POLICY_REJECTED_EVIDENCE")
    data class EvidenceOnly(val cause: CallersCauseDocument) : SitesInterpretationDocument
}

/**
 * The status of a page, which must agree with its reply: a qualified page holds proven rows of an incomplete answer.
 */
@Serializable
internal enum class SitesPageStatus {
    COMPLETE,
    PARTIAL,
}

@Serializable internal data class SitesCoverageDocument(val exhaustive: Boolean)

@Serializable
internal data class SitesQuestionDocument(@SerialName("proof_model") val proofModel: QueryProofModelDocument)

/** A deferred evidence entry counts; its detail stays on the retained result. */
@Serializable internal class SitesDeferredEntryDocument

/** A row of an occurrences page. Any other row type is outside the sites contract and fails the decode. */
@Serializable
internal sealed interface SitesRowDocument {
    val site: SitesOccurrenceDocument
    val context: RelationReferenceContextDocument

    @Serializable
    @SerialName("REFERENCE_OCCURRENCE")
    data class Reference(val occurrence: SitesReferenceDocument) : SitesRowDocument {
        override val site: SitesOccurrenceDocument
            get() = occurrence.occurrence

        override val context: RelationReferenceContextDocument
            get() = occurrence.context
    }

    /** A relation occurrence, such as a caller edge, is a code occurrence. */
    @Serializable
    @SerialName("OCCURRENCE")
    data class Relation(val relation: SitesRelationDocument) : SitesRowDocument {
        override val site: SitesOccurrenceDocument
            get() = relation.occurrence

        override val context: RelationReferenceContextDocument
            get() = RelationReferenceContextDocument.CODE
    }
}

@Serializable
internal data class SitesReferenceDocument(
    val occurrence: SitesOccurrenceDocument,
    val context: RelationReferenceContextDocument,
)

@Serializable internal data class SitesRelationDocument(val occurrence: SitesOccurrenceDocument)

@Serializable
internal data class SitesOccurrenceDocument(
    @SerialName("candidate_selector") val candidateSelector: String,
    val file: String,
    val range: SitesRangeDocument,
)

@Serializable internal data class SitesRangeDocument(@SerialName("start_inclusive") val startInclusive: Int)

/** The line span of a `source read` document; only its first line places a site. */
@Serializable internal data class SitesSourceDocument(val text: SitesSourceTextDocument)

@Serializable internal data class SitesSourceTextDocument(val lines: SitesSourceLinesDocument)

@Serializable internal data class SitesSourceLinesDocument(@SerialName("start_inclusive") val startInclusive: Int)

/**
 * The completeness summary of one collected answer, in the field order that the recipe shell matches. [state] is
 * complete exactly when [gaps] is empty: [of] computes both from the same facts, so they cannot disagree.
 */
@OptIn(ExperimentalSerializationApi::class)
@ConsistentCopyVisibility
@Serializable
internal data class SitesCompleteness
private constructor(
    val state: CompletenessState,
    val failures: Int?,
    val omissions: Int?,
    val total: Int,
    @SerialName("excluded_callback_calls") val excludedCallbackCalls: Int,
    @SerialName("proof_model") val proofModel: QueryProofModelDocument,
    /** The files that no import can read and that can hold a site. */
    @EncodeDefault(EncodeDefault.Mode.NEVER) @SerialName("not_imported") val notImported: List<String> = emptyList(),
    /** The libraries that Kast cannot read. Each file of their modules can hold a site. */
    @EncodeDefault(EncodeDefault.Mode.NEVER)
    @SerialName("unreadable_libraries")
    val unreadableLibraries: List<QueryUnreadableLibraryDocument> = emptyList(),
    val gaps: List<CompletenessGap>,
) {
    companion object {
        /** The summary of a complete first page and every page read after it. */
        fun of(
            exhaustive: Boolean,
            failures: Int?,
            omissions: Int?,
            total: Int,
            excludedCallbackCalls: Int,
            proofModel: QueryProofModelDocument,
            evidenceComplete: Boolean,
            notImported: List<String> = emptyList(),
            unreadableLibraries: List<QueryUnreadableLibraryDocument> = emptyList(),
            /** The gaps of a listing that accepted a partial answer, empty when the listing is complete. */
            listing: List<CompletenessGap> = emptyList(),
        ): SitesCompleteness {
            val gaps = (pageGaps(exhaustive, failures, omissions, evidenceComplete) + listing).canonicalGaps()
            val state = if (gaps.isEmpty()) CompletenessState.COMPLETE else CompletenessState.PARTIAL
            return SitesCompleteness(
                state = state,
                failures = failures,
                omissions = omissions,
                total = total,
                excludedCallbackCalls = excludedCallbackCalls,
                proofModel = proofModel,
                notImported = notImported,
                unreadableLibraries = unreadableLibraries,
                gaps = gaps,
            )
        }
    }
}

/**
 * The completeness of one composed report or one of its lists: the one shape that every agent command prints. [state]
 * is complete exactly when [gaps] is empty, as [of] derives both from the same gaps. Neither detail restates the state
 * or the kind of a gap: [cause] is the reason that Kast names for a rejected completion behind a PARTIAL_REPLY gap, and
 * [reasons] locate each part of a report, such as one file or one declaration's list, that its gaps leave open.
 */
@OptIn(ExperimentalSerializationApi::class)
@ConsistentCopyVisibility
@Serializable
internal data class ReportCompleteness
private constructor(
    val state: CompletenessState,
    val gaps: List<CompletenessGap>,
    @EncodeDefault(EncodeDefault.Mode.NEVER) val cause: QueryCompletionUnprovenReason? = null,
    @EncodeDefault(EncodeDefault.Mode.NEVER) val reasons: List<String> = emptyList(),
) {
    /** True exactly when the report or list proves every row in its scope. */
    fun proven(): Boolean = state == CompletenessState.COMPLETE

    companion object {
        val COMPLETE = ReportCompleteness(CompletenessState.COMPLETE, emptyList())

        /** A partial report names at least one gap; a reason never stands without one. */
        fun of(gaps: Collection<CompletenessGap>, reasons: List<String> = emptyList()): ReportCompleteness {
            val canonical = gaps.canonicalGaps()
            require(canonical.isNotEmpty() || reasons.isEmpty()) { "A completeness reason needs a gap" }
            val state = if (canonical.isEmpty()) CompletenessState.COMPLETE else CompletenessState.PARTIAL
            return ReportCompleteness(state, canonical, reasons = reasons.distinct())
        }

        /**
         * The completeness of a callers listing that Kast did not prove complete: the [gap] that stopped the listing,
         * with each gap that the coverage and evidence of its page leave.
         */
        fun of(gap: CallersGap, page: List<CompletenessGap>): ReportCompleteness =
            ReportCompleteness(
                CompletenessState.PARTIAL,
                (page + gap.completenessGaps()).canonicalGaps(),
                (gap as? CallersGap.Unproven)?.cause,
            )
    }
}

/** The gaps that [this] names, as every completeness summary names them. A partial listing never covers its scope. */
internal fun CallersGap.completenessGaps(): List<CompletenessGap> =
    when (this) {
        CallersGap.Qualified,
        is CallersGap.Unproven -> listOf(CompletenessGap.NOT_EXHAUSTIVE, CompletenessGap.PARTIAL_REPLY)
        CallersGap.EvidenceIncomplete -> listOf(CompletenessGap.EVIDENCE_INCOMPLETE)
    }

/** Whether a collected answer proves every row in its scope, or only a known minimum. */
@Serializable
internal enum class CompletenessState {
    COMPLETE,
    PARTIAL,
}

/** One listed site: where it is, how Kast classified it and its line without leading space. */
@OptIn(ExperimentalSerializationApi::class)
@Serializable
internal data class SitesSite(
    val file: String,
    val line: Int,
    val context: RelationReferenceContextDocument,
    /** The UTF-16 column within the line, absent when Kast placed the line from the candidate. */
    @EncodeDefault(EncodeDefault.Mode.NEVER) val column: Int? = null,
    /** The line without leading space, absent when the request omits line text. */
    @EncodeDefault(EncodeDefault.Mode.NEVER) val text: String? = null,
)

/** A position that Kast resolved, so a text search must not report it. Without a column, the whole line counts. */
@OptIn(ExperimentalSerializationApi::class)
@Serializable
internal data class SitesAccountedPosition(
    val file: String,
    val line: Int,
    @EncodeDefault(EncodeDefault.Mode.NEVER) val column: Int? = null,
)

@OptIn(ExperimentalSerializationApi::class)
@Serializable
internal data class SitesReport(
    val completeness: SitesCompleteness,
    @SerialName("uses") val sites: List<SitesSite>,
    @SerialName("documentation_links") val documentationLinks: Int,
    @SerialName("import_lines") val importLines: Int,
    @SerialName("callable_references") val callableReferences: Int,
    val labels: Int,
    /** Present only when requested with `--accounted`. */
    @EncodeDefault(EncodeDefault.Mode.NEVER) val accounted: List<SitesAccountedPosition>? = null,
)

@OptIn(ExperimentalSerializationApi::class)
@Serializable
internal data class SitesRefusal(
    /** First, as the recipe shell reads a refusal from its opening characters. */
    @EncodeDefault(EncodeDefault.Mode.ALWAYS) val type: SitesRefusalType = SitesRefusalType.RECIPE_REJECTED,
    @kotlinx.serialization.SerialName("failure") val reason: SitesRefusalReason,
)

@Serializable
internal enum class SitesRefusalType {
    RECIPE_REJECTED
}

/** Each reason the sites command cannot state its sites, with the shell status it exits with. */
@Serializable
internal enum class SitesRefusalReason(val exit: PublicShellExit) {
    /** A complete page did not decode as an occurrences page or a source read. */
    PAGE_UNREADABLE(PublicShellExit.PROTOCOL),
    /** A row names no candidate that Kast can place. */
    CANDIDATE_MISSING(PublicShellExit.PROTOCOL),
    /** Neither the file nor Kast places the row on a line. */
    LINE_UNAVAILABLE(PublicShellExit.PROTOCOL),
    /** The file holds no line at the position Kast gave. */
    SOURCE_LINE_UNREADABLE(PublicShellExit.IO),
    /** A first page has more rows but no retained result to read them from. */
    PAGES_NOT_RETAINED(PublicShellExit.PROTOCOL),
    /** A row page did not advance its cursor. */
    ROW_CURSOR_STALLED(PublicShellExit.PROTOCOL),
    /** An evidence page did not advance its cursor. */
    EVIDENCE_CURSOR_STALLED(PublicShellExit.PROTOCOL),
    /** A query for the declaration keys of callers stopped early, so the calls of each declaration are not known. */
    CALLER_KEYS_PARTIAL(PublicShellExit.SEMANTIC),
    /** A complete query for the declaration keys of callers has no row for one of them. */
    CALLER_KEY_MISSING(PublicShellExit.PROTOCOL),
}

/** Decodes published pages: unread fields are ignored, every read field keeps its contract. */
internal val sitesPageJson = Json { ignoreUnknownKeys = true }

/** Encodes reports compactly, with every required field, in declaration order. */
internal val sitesReportJson = Json { encodeDefaults = true }
