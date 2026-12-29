package io.github.amichne.kast.cli.publicshell

import io.github.amichne.kast.cli.rpc.ToolRpcReply
import io.github.amichne.kast.kernel.Refinement
import io.github.amichne.kast.protocol.contract.CompletenessGap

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
    /**
     * The answer that the references query accepts. A partial answer lists the confirmed sites and reports them as
     * partial with their gaps.
     */
    val acceptedCompleteness: CliAcceptedCompleteness = CliAcceptedCompleteness.COMPLETE,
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
        val listing =
            when (val pages = listing(request)) {
                is Refinement.Rejected -> return pages.failure
                is Refinement.Refined -> pages.value
            }
        val read = listing.read
        val completeness = read.first.completeness(read.evidenceComplete, listing.listingGaps())
        return when (val classified = SitesClassification(request, files, pager::line).classify(read.rows)) {
            is Refinement.Rejected -> classified.failure
            is Refinement.Refined -> SitesOutcome.Reported(classified.value.report(completeness, request.accounting))
        }
    }

    /**
     * A complete-only read admits only complete pages and passes any other reply through unchanged. A read that accepts
     * a partial answer also keeps the confirmed rows of a qualified page or of an unproven completion.
     */
    private fun listing(request: SitesRequest): Refinement<CallersListing<SitesRowDocument>, SitesStop> =
        when (request.acceptedCompleteness) {
            CliAcceptedCompleteness.COMPLETE ->
                when (
                    val pages =
                        pager.read(
                            firstAction(request),
                            CliOutput.Occurrences,
                            SitesRowDocument.serializer(),
                            PageAdmission.COMPLETE,
                        )
                ) {
                    is Refinement.Rejected -> pages
                    is Refinement.Refined -> Refinement.Refined(CallersListing.Complete(pages.value))
                }
            CliAcceptedCompleteness.PARTIAL -> pager.callersListing(firstAction(request), SitesRowDocument.serializer())
        }
}

/** The gaps that kept a listing from being complete, named as completeness gaps. */
internal fun CallersListing<*>.listingGaps(): List<CompletenessGap> =
    when (this) {
        is CallersListing.Complete -> emptyList()
        is CallersListing.Incomplete -> gap.completenessGaps()
    }

internal fun SitesPageDocument<*>.completeness(
    evidenceComplete: Boolean,
    listing: List<CompletenessGap>,
): SitesCompleteness =
    SitesCompleteness.of(
        exhaustive = coverage.exhaustive,
        failures = evidenceSummary?.failureCount?.value,
        omissions = evidenceSummary?.omissionCount?.value,
        total = rowWindow?.total?.value ?: items.size,
        excludedCallbackCalls = evidenceSummary?.excludedCallbackCalls?.value ?: 0,
        proofModel = question.proofModel,
        evidenceComplete = evidenceComplete,
        notImported = evidenceSummary?.omissionSamples?.notImported().orEmpty().map { it.value },
        unreadableLibraries = evidenceSummary?.unreadableLibraries?.values.orEmpty(),
        listing = listing,
    )

/**
 * `query --ref R --relation references --output occurrences [scope] [--accepted-completeness] --retain` with the page
 * budget.
 */
internal fun firstAction(request: SitesRequest): CliAction =
    CliAction.Run(
        source = CliSource.References(listOf(request.reference)),
        steps = listOf(CliExpandRelation(CliRelation.REFERENCES, request.domain)),
        terminalStep = CliTerminal.Emit(CliOutput.Occurrences),
        retention = CliRetention.RETAIN,
        executionBudget = sitesBudget,
        acceptedCompleteness = request.acceptedCompleteness,
    )
