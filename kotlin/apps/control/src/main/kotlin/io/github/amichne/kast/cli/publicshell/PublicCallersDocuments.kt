@file:OptIn(kotlinx.serialization.ExperimentalSerializationApi::class)

package io.github.amichne.kast.cli.publicshell

import io.github.amichne.kast.protocol.contract.QueryCallableReferenceReasonDocument
import io.github.amichne.kast.protocol.contract.QueryCompletionUnprovenReason
import io.github.amichne.kast.protocol.contract.QueryOmissionSamplesDocument
import io.github.amichne.kast.protocol.contract.QueryProofModelDocument
import io.github.amichne.kast.protocol.wire.presentation.RelationCallerAttributionCliDocument
import kotlinx.serialization.EncodeDefault
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable

/** A row of a callers occurrences page. Any other row type is outside the callers contract and fails the decode. */
@Serializable
internal sealed interface CallersRowDocument {
    /** The exact ref of the caller, copied unchanged. */
    val ref: String
    val relation: CallersRelationDocument

    @Serializable
    @SerialName("OCCURRENCE")
    data class Occurrence(override val ref: String, override val relation: CallersRelationDocument) : CallersRowDocument
}

/** One call: the declaration that runs it, where the call is, and why Kast names that declaration its caller. */
@Serializable
internal data class CallersRelationDocument(
    val source: CallersSourceDocument,
    val occurrence: SitesOccurrenceDocument,
    val attribution: RelationCallerAttributionCliDocument,
)

@Serializable
internal data class CallersSourceDocument(
    val name: String,
    @SerialName("qualified_identity") val qualifiedIdentity: String? = null,
)

/** The cause of an unproven completion: only its reason is read; the rest stays on the rejection. */
@Serializable internal data class CallersCompletionDetailDocument(val cause: CallersCauseDocument)

@Serializable internal data class CallersCauseDocument(val type: QueryCompletionUnprovenReason)

/** One caller and every call it runs to the selected declaration. */
@Serializable
internal data class CallersCaller(
    /** The caller's qualified name, or its simple name when it has none. */
    val caller: String,
    /** An issued exact reference, copied unchanged. */
    val ref: String,
    @SerialName("uses") val sites: List<CallersSite>,
)

@Serializable
internal data class CallersSite(
    val file: String,
    val line: Int,
    val attribution: RelationCallerAttributionCliDocument,
)

/**
 * A callable reference such as `::f` to the declaration that no caller row credits, on its line, with Kast's reason.
 * The compiler passes it as a function object, so the function that encloses it does not call the declaration there.
 */
@Serializable
internal data class CallersCallableReference(
    val file: String,
    val line: Int,
    val reason: QueryCallableReferenceReasonDocument,
)

/** Why a callers answer is not proven complete. */
@Serializable
internal sealed interface CallersGap {
    /** A page was qualified: its rows are proven, but its coverage is not. */
    @Serializable @SerialName("PARTIAL") data object Qualified : CallersGap

    /** Every row was read, but a page deferred evidence that the completeness summary needs. */
    @Serializable @SerialName("EVIDENCE_INCOMPLETE") data object EvidenceIncomplete : CallersGap

    /** Kast rejected the completion and retained the callers it proved. */
    @Serializable @SerialName("UNPROVEN") data class Unproven(val cause: QueryCompletionUnprovenReason) : CallersGap
}

/** The source uses that an incomplete answer lists beside its proven callers. */
@Serializable
internal sealed interface CallersSourceUses {
    /**
     * Every source use of the declaration in the same scope that no listed call or listed callable reference accounts
     * for, on its line. A use names where the call text is, not who runs it.
     */
    @Serializable
    @SerialName("LISTED")
    data class Listed(
        @SerialName("uses") val sites: List<SitesSite>,
        /** The uses at the position of a listed call or a listed callable reference, which the report accounts for. */
        val accounted: Int,
    ) : CallersSourceUses

    /** The sites command refused to list them, for [reason]. */
    @Serializable @SerialName("REFUSED") data class Refused(val reason: SitesRefusalReason) : CallersSourceUses

    /** Kast did not prove the references query complete, so no use list is given. */
    @Serializable @SerialName("NOT_COMPLETE") data object NotComplete : CallersSourceUses
}

/**
 * The report of `kast query callers`. Its [completeness] is the one statement of whether every caller is listed, so the
 * report carries no type tag: [encodeCallersReport] writes each case with its own serializer.
 */
internal sealed interface CallersReport {
    val completeness: ReportCompleteness
    val callers: List<CallersCaller>

    /** Every callable reference to the declaration that no caller row credits, in file and offset order. */
    val callableReferenceSites: List<CallersCallableReference>

    /** The callable references past the protocol collection limit, which Kast counts and does not list. */
    val unlistedCallableReferences: Int

    /** Every caller in the requested scope. */
    @Serializable
    data class Complete(
        @EncodeDefault(EncodeDefault.Mode.ALWAYS)
        override val completeness: ReportCompleteness = ReportCompleteness.COMPLETE,
        override val callers: List<CallersCaller>,
        /** An issued retained-result reference, copied unchanged. */
        val result: String,
        @SerialName("proof_model") val proofModel: QueryProofModelDocument,
        @SerialName("excluded_callback_calls") val excludedCallbackCalls: Int,
        @SerialName("callable_reference_sites") override val callableReferenceSites: List<CallersCallableReference>,
        @SerialName("unlisted_callable_references") override val unlistedCallableReferences: Int,
    ) : CallersReport {
        init {
            require(completeness.state == CompletenessState.COMPLETE) { "A complete callers report is complete" }
        }
    }

    /** The proven callers, the reason the rest is open, and every source use in the same scope. */
    @Serializable
    data class Incomplete(
        /** Partial, with the gap that keeps the rest open; see [ReportCompleteness.of]. */
        override val completeness: ReportCompleteness,
        override val callers: List<CallersCaller>,
        /** An issued retained-result reference, copied unchanged. */
        val result: String,
        @SerialName("proof_model") val proofModel: QueryProofModelDocument,
        @SerialName("excluded_callback_calls") val excludedCallbackCalls: Int,
        @SerialName("callable_reference_sites") override val callableReferenceSites: List<CallersCallableReference>,
        @SerialName("unlisted_callable_references") override val unlistedCallableReferences: Int,
        @SerialName("source_uses") val sourceUses: CallersSourceUses,
        /** Where Kast omitted items that can hide callers, each as its file, range and reason. */
        @EncodeDefault(EncodeDefault.Mode.NEVER)
        @SerialName("omission_samples")
        val omissionSamples: QueryOmissionSamplesDocument = QueryOmissionSamplesDocument.None,
    ) : CallersReport {
        init {
            require(completeness.state == CompletenessState.PARTIAL) { "An incomplete callers report is partial" }
        }

        @EncodeDefault(EncodeDefault.Mode.ALWAYS)
        val instruction: String =
            "These callers are proven; others can exist. Each listed source use and callable reference has no proven " +
                "caller. Do not report the function that encloses it as its caller. Read its source, or select a reviewed declared effect set with --declared-effects."
    }
}

/** The one egress of a callers report: its case's own fields, led by its completeness. */
internal fun encodeCallersReport(report: CallersReport): String =
    when (report) {
        is CallersReport.Complete -> sitesReportJson.encodeToString(CallersReport.Complete.serializer(), report)
        is CallersReport.Incomplete -> sitesReportJson.encodeToString(CallersReport.Incomplete.serializer(), report)
    }

@Serializable
internal data class CallersRefusal(
    /** First, as the recipe shell reads a refusal from its opening characters. */
    @EncodeDefault(EncodeDefault.Mode.ALWAYS) val type: SitesRefusalType = SitesRefusalType.RECIPE_REJECTED,
    @kotlinx.serialization.SerialName("failure") val reason: CallersRefusalReason,
)

/** Each reason the callers command states no report, other than a page refusal, with its exit status. */
@Serializable
internal enum class CallersRefusalReason(val exit: PublicShellExit) {
    /** A read retained no result, though the command asked for one. */
    RESULT_NOT_RETAINED(PublicShellExit.PROTOCOL),
    /** A page carried no evidence summary, so the callable references that no caller row credits are unknown. */
    EVIDENCE_SUMMARY_MISSING(PublicShellExit.PROTOCOL),
}
