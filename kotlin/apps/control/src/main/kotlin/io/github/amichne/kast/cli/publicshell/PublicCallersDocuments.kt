@file:OptIn(kotlinx.serialization.ExperimentalSerializationApi::class)

package io.github.amichne.kast.cli.publicshell

import io.github.amichne.kast.protocol.contract.QueryCompletionUnprovenReason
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
    @SerialName("occurrence")
    data class Occurrence(override val ref: String, override val relation: CallersRelationDocument) : CallersRowDocument
}

/** One call: the declaration that runs it, where the call is, and why Kast names that declaration its caller. */
@Serializable
internal data class CallersRelationDocument(
    val source: CallersSourceDocument,
    val occurrence: SitesOccurrenceDocument,
    val attribution: RelationCallerAttributionCliDocument,
)

@Serializable internal data class CallersSourceDocument(val name: String, val qualifiedIdentity: String? = null)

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
    val sites: List<CallersSite>,
)

@Serializable
internal data class CallersSite(
    val file: String,
    val line: Int,
    val attribution: RelationCallerAttributionCliDocument,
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
     * Every source use of the declaration in the same scope that no listed call accounts for, on its line. A use names
     * where the call text is, not who runs it. Callable references such as `::f` are only counted.
     */
    @Serializable
    @SerialName("LISTED")
    data class Listed(
        val sites: List<SitesSite>,
        /** The uses at the position of a listed call, which the callers already account for. */
        val accounted: Int,
        @SerialName("callable_references") val callableReferences: Int,
    ) : CallersSourceUses

    /** The sites command refused to list them, for [reason]. */
    @Serializable @SerialName("REFUSED") data class Refused(val reason: SitesRefusalReason) : CallersSourceUses

    /** Kast did not prove the references query complete, so no use list is given. */
    @Serializable @SerialName("NOT_COMPLETE") data object NotComplete : CallersSourceUses
}

/** The report of `kast query callers`. */
@Serializable
internal sealed interface CallersReport {
    val callers: List<CallersCaller>

    /** Every caller in the requested scope. */
    @Serializable
    @SerialName("complete")
    data class Complete(
        override val callers: List<CallersCaller>,
        /** An issued retained-result reference, copied unchanged. */
        val result: String,
        @SerialName("proof_model") val proofModel: QueryProofModelDocument,
        @SerialName("excluded_callback_calls") val excludedCallbackCalls: Int,
    ) : CallersReport

    /** The proven callers, the reason the rest is open, and every source use in the same scope. */
    @Serializable
    @SerialName("incomplete")
    data class Incomplete(
        val gap: CallersGap,
        override val callers: List<CallersCaller>,
        /** An issued retained-result reference, copied unchanged. */
        val result: String,
        @SerialName("proof_model") val proofModel: QueryProofModelDocument,
        @SerialName("excluded_callback_calls") val excludedCallbackCalls: Int,
        @SerialName("source_uses") val sourceUses: CallersSourceUses,
    ) : CallersReport {
        @EncodeDefault(EncodeDefault.Mode.ALWAYS)
        val instruction: String =
            "These callers are proven; others can exist. Each listed source use has no proven caller. Do not report " +
                "the function that encloses it as its caller. Read its source, or select a reviewed declared effect set with --declared-effects."
    }
}

@Serializable
internal data class CallersRefusal(
    /** First, as the recipe shell reads a refusal from its opening characters. */
    @EncodeDefault(EncodeDefault.Mode.ALWAYS) val type: SitesRefusalType = SitesRefusalType.RECIPE_REJECTED,
    val reason: CallersRefusalReason,
)

/** Each reason the callers command states no report, other than a page refusal, with its exit status. */
@Serializable
internal enum class CallersRefusalReason(val exit: PublicShellExit) {
    /** A read retained no result, though the command asked for one. */
    RESULT_NOT_RETAINED(PublicShellExit.PROTOCOL)
}
