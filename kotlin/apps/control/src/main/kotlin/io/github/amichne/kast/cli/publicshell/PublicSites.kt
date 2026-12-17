package io.github.amichne.kast.cli.publicshell

import io.github.amichne.kast.cli.rpc.ToolRpcReply
import io.github.amichne.kast.kernel.Refinement

/** A callable reference such as `::f` names a value, not a call: it only counts unless a caller lists it as a use. */
internal enum class SitesCallableReferences {
    COUNTED,
    LISTED,
}

/** The resolved positions a text search must not report again, returned only on request because each costs a line. */
internal enum class SitesAccounting {
    OMITTED,
    REPORTED,
}

/**
 * Whether each listed site carries its line text. A caller that reads only positions omits it, so the report grows with
 * the number of sites and not with the length of their lines.
 */
internal enum class SitesLineText {
    LISTED,
    OMITTED,
}

internal data class SitesRequest(
    /** An issued exact reference, copied unchanged; query admission owns its syntax. */
    val reference: String,
    val domain: CliSourceDomain?,
    val callableReferences: SitesCallableReferences = SitesCallableReferences.COUNTED,
    val accounting: SitesAccounting = SitesAccounting.OMITTED,
    val lineText: SitesLineText = SitesLineText.LISTED,
)

/** One call of the installed query tool: its reply and the output the public shell prints for that reply. */
internal data class SitesExchange(val reply: ToolRpcReply, val prepared: PublicPreparedOutput)

/** The installed query tool, as one admitted request at a time. */
internal fun interface SitesTool {
    fun call(action: CliAction): SitesExchange
}

/** The bytes of a workspace file named as a page names it, or null when it cannot be read. */
internal fun interface SitesFiles {
    fun read(file: String): ByteArray?
}

internal sealed interface SitesOutcome {
    data class Reported(val report: SitesReport) : SitesOutcome
}

/** Why the sites command stops before a report. */
internal sealed interface SitesStop : SitesOutcome {
    data class Refused(val reason: SitesRefusalReason) : SitesStop

    /** A reply that the public shell would not print as complete, printed unchanged with its exit status. */
    data class Passed(val output: PublicPreparedOutput, val reply: ToolRpcReply) : SitesStop
}

/**
 * The reference sites of one declaration: every page of one retained references query, its completeness settled on all
 * of its evidence, and each occurrence placed on its source line and classified.
 */
internal class SitesCollector(tool: SitesTool, private val files: SitesFiles) {
    private val pager = RetainedPager(tool)

    fun collect(request: SitesRequest): SitesOutcome {
        val read =
            when (
                val pages =
                    pager.read(
                        firstAction(request),
                        CliOutput.Occurrences,
                        SitesRowDocument.serializer(),
                        PageAdmission.COMPLETE,
                    )
            ) {
                is Refinement.Rejected -> return pages.failure
                is Refinement.Refined -> pages.value
            }
        val completeness = read.first.completeness(read.evidenceComplete)
        return when (val classified = SitesClassification(request, files, pager::line).classify(read.rows)) {
            is Refinement.Rejected -> classified.failure
            is Refinement.Refined -> SitesOutcome.Reported(classified.value.report(completeness, request.accounting))
        }
    }
}

private fun SitesPageDocument<*>.completeness(evidenceComplete: Boolean): SitesCompleteness =
    SitesCompleteness(
        type = SitesReplyType.COMPLETE,
        status = SitesReplyType.COMPLETE,
        exhaustive = coverage.exhaustive,
        failures = evidenceSummary?.failureCount?.value,
        omissions = evidenceSummary?.omissionCount?.value,
        total = rowWindow?.total?.value ?: items.size,
        excludedCallbackCalls = evidenceSummary?.excludedCallbackCalls?.value ?: 0,
        completion = question.completion,
        evidenceComplete = evidenceComplete,
    )

/** `query --ref R --relation references --output occurrences [scope] --retain` with the page budget. */
internal fun firstAction(request: SitesRequest): CliAction =
    CliAction.Run(
        source = CliSource.References(listOf(request.reference)),
        steps = listOf(CliExpandRelation(CliRelation.REFERENCES, request.domain)),
        terminalStep = CliTerminal.Emit(CliOutput.Occurrences),
        retention = CliRetention.RETAIN,
        executionBudget = sitesBudget,
    )
