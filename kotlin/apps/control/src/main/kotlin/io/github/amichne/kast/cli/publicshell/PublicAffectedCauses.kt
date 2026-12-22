package io.github.amichne.kast.cli.publicshell

import io.github.amichne.kast.cli.rpc.ToolRpcFailure
import io.github.amichne.kast.cli.rpc.ToolRpcReply
import io.github.amichne.kast.kernel.Refinement
import io.github.amichne.kast.protocol.contract.CompletenessGap
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable

/**
 * Why one use list is not proven complete. [gaps] name what kind of gap it leaves; [detail] names only what the gaps do
 * not, such as Kast's rejection, and is null when the gaps say it all.
 */
internal sealed interface AffectedUsesCause {
    val detail: String?

    /**
     * Kast rejected the list. [type] is its rejection type, [cause] the type of its detail's cause, and [omissions] the
     * omission reasons of its evidence, each copied only when it is one of the identifier forms Kast prints.
     */
    data class Rejected(val type: String, val cause: String?, val omissions: List<String>) : AffectedUsesCause {
        override val detail: String
            get() = listOfNotNull(type, cause, omissions.joinToString("+").ifEmpty { null }).joinToString("/")
    }

    /** A qualified reply: its rows are proven, but its coverage is not. */
    data object Qualified : AffectedUsesCause {
        override val detail: String? = null
    }

    /** The tool refused the request before any query ran. */
    data class Failure(val failure: ToolRpcFailure) : AffectedUsesCause {
        override val detail: String
            get() = "rejected/${failure.name}"
    }

    /** Any other reply, named by the exit the public shell gives it. */
    data class Stopped(val exit: PublicShellExit) : AffectedUsesCause {
        override val detail: String
            get() = "exit/${exit.name}"
    }

    /** A page that this command could not read. */
    data class Refused(val reason: SitesRefusalReason) : AffectedUsesCause {
        override val detail: String
            get() = reason.name
    }

    /** Every page was read, but the completeness summary proves less than every use. */
    data class Incomplete(val gaps: List<CompletenessGap>) : AffectedUsesCause {
        override val detail: String? = null
    }

    /** The list is proven, but the declarations of its file are qualified, so the declaration itself is not. */
    data object DeclarationsQualified : AffectedUsesCause {
        override val detail: String = "DECLARATIONS_PARTIAL"
    }
}

/** The gaps that [this] leaves in a use list. A reply that stopped the list proves none of its rows. */
internal fun AffectedUsesCause.gaps(): List<CompletenessGap> =
    when (this) {
        is AffectedUsesCause.Rejected,
        AffectedUsesCause.Qualified,
        is AffectedUsesCause.Failure,
        is AffectedUsesCause.Stopped,
        is AffectedUsesCause.Refused -> listOf(CompletenessGap.PARTIAL_REPLY)
        is AffectedUsesCause.Incomplete -> gaps
        AffectedUsesCause.DeclarationsQualified -> listOf(CompletenessGap.PARTIAL_REPLY)
    }

/** The cause of a use list that stopped before its report. */
internal fun SitesStop.cause(): AffectedUsesCause =
    when (this) {
        is SitesStop.Refused -> AffectedUsesCause.Refused(reason)
        is SitesStop.Passed ->
            when (val reply = reply) {
                is ToolRpcReply.RejectedDocument -> rejectedCause(reply)
                is ToolRpcReply.Qualified -> AffectedUsesCause.Qualified
                is ToolRpcReply.Rejected -> AffectedUsesCause.Failure(reply.failure)
                is ToolRpcReply.Complete,
                is ToolRpcReply.Catalog -> AffectedUsesCause.Stopped(output.exit)
            }
    }

private fun SitesStop.Passed.rejectedCause(reply: ToolRpcReply.RejectedDocument): AffectedUsesCause {
    val decoded = decode(reply.document, AffectedUsesRejectedDocument.serializer(), SitesRefusalReason.PAGE_UNREADABLE)
    val rejection =
        (decoded as? Refinement.Refined)?.value?.rejection?.takeIf { identifier.matches(it.type) }
            ?: return AffectedUsesCause.Stopped(output.exit)
    val detail = rejection.detail
    return AffectedUsesCause.Rejected(
        rejection.type,
        detail?.cause?.type?.takeIf(identifier::matches),
        detail?.evidence?.state?.summary?.omissionReasons.orEmpty().filter(identifier::matches),
    )
}

private val identifier = Regex("[A-Za-z_-]+")

/** The fields of a rejected use list that name why it is not proven. */
@Serializable internal data class AffectedUsesRejectedDocument(val rejection: AffectedUsesRejectionDocument? = null)

@Serializable
internal data class AffectedUsesRejectionDocument(val type: String, val detail: AffectedUsesRejectionDetail? = null)

@Serializable
internal data class AffectedUsesRejectionDetail(
    val cause: AffectedTypedDocument? = null,
    val evidence: AffectedUsesEvidenceDocument? = null,
)

@Serializable internal data class AffectedTypedDocument(val type: String)

@Serializable
internal data class AffectedUsesEvidenceDocument(
    @SerialName("original_evidence_summary_state") val state: AffectedSummaryStateDocument? = null
)

@Serializable internal data class AffectedSummaryStateDocument(val summary: AffectedOmissionSummaryDocument? = null)

@Serializable
internal data class AffectedOmissionSummaryDocument(
    @SerialName("omission_reasons") val omissionReasons: List<String> = emptyList()
)

/** A use list that is not proven complete, as one reason of the report's completeness, with its cause's detail. */
internal data class AffectedUsesIncomplete(val name: String, val file: String, val cause: AffectedUsesCause) :
    AffectedReason {
    override val text: String
        get() = "USES_INCOMPLETE:$name:$file" + (cause.detail?.let { ":$it" } ?: "")
}

/**
 * The changed lines inside no declaration, as `FILE:FIRST-LAST` ranges in diff order. At most
 * [AFFECTED_UNMAPPED_RANGES] are kept; `unmapped_lines` counts every line.
 */
internal fun unmappedRanges(lines: List<Pair<String, Int>>): List<String> {
    val ranges = mutableListOf<Triple<String, Int, Int>>()
    for ((file, line) in lines) {
        val last = ranges.lastOrNull()
        if (last != null && last.first == file && last.third + 1 == line)
            ranges[ranges.lastIndex] = last.copy(third = line)
        else ranges += Triple(file, line, line)
    }
    return ranges.take(AFFECTED_UNMAPPED_RANGES).map { (file, first, last) -> "$file:$first-$last" }
}

internal const val AFFECTED_UNMAPPED_RANGES = 64
