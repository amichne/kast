package io.github.amichne.kast.cli.publicshell

import io.github.amichne.kast.cli.rpc.ToolRpcReply
import io.github.amichne.kast.kernel.Refinement
import io.github.amichne.kast.protocol.contract.CompletenessGap
import io.github.amichne.kast.protocol.contract.QueryCallableReferences
import io.github.amichne.kast.protocol.contract.QueryDeclaredEffectSetsDocument
import io.github.amichne.kast.protocol.contract.QueryResultRetention
import io.github.amichne.kast.protocol.contract.pageGaps
import kotlinx.serialization.KSerializer
import kotlinx.serialization.json.JsonObject

internal data class CallersRequest(
    /** An issued exact reference, copied unchanged; query admission owns its syntax. */
    val reference: String,
    /** The relation scope of the callers query, and of the source uses that an incomplete answer lists. */
    val domain: CliSourceDomain?,
    /** The declared effect sets of the callers query. The source uses read no declared effect. */
    val declaredEffects: QueryDeclaredEffectSetsDocument?,
    /**
     * The answer that the callers query accepts. The source uses always accept only a complete answer, because a
     * partial list of uses cannot show which calls have no proven caller.
     */
    val acceptedCompleteness: CliAcceptedCompleteness = CliAcceptedCompleteness.COMPLETE,
)

/** How one callers command ends. Each outcome names its own exit status. */
internal sealed interface CallersOutcome {
    data class Reported(val report: CallersReport) : CallersOutcome

    data class Refused(val reason: CallersRefusalReason) : CallersOutcome

    /** A page read stopped: a page refusal, or a reply printed unchanged with its exit status. */
    data class Stopped(val stop: SitesStop) : CallersOutcome
}

/**
 * The callers of one declaration, with the recovery that a rejected callers question needs. A complete answer lists
 * every caller. An answer that Kast cannot prove keeps the callers it proved, names why the rest is open, and lists
 * every source use of the declaration in the same scope, so a reader can inspect the calls that have no proven caller
 * without another query.
 */
internal class CallersCollector(private val tool: SitesTool, private val files: SitesFiles) {
    private val pager = RetainedPager(tool)

    fun collect(request: CallersRequest): CallersOutcome =
        when (val read = pager.callersListing(callersRunAction(request), CallersRowDocument.serializer())) {
            is Refinement.Rejected -> CallersOutcome.Stopped(read.failure)
            is Refinement.Refined ->
                when (val listing = read.value) {
                    is CallersListing.Complete -> complete(listing.read)
                    is CallersListing.Incomplete -> incomplete(request, listing.read, listing.gap)
                }
        }

    private fun complete(read: RetainedRows<CallersRowDocument>): CallersOutcome {
        val result = retainedResult(read) ?: return CallersOutcome.Refused(CallersRefusalReason.RESULT_NOT_RETAINED)
        val summary =
            read.first.evidenceSummary ?: return CallersOutcome.Refused(CallersRefusalReason.EVIDENCE_SUMMARY_MISSING)
        val lines = CallersLines(files, pager)
        val placed =
            when (val grouped = callers(read.rows, lines)) {
                is Refinement.Rejected -> return CallersOutcome.Stopped(grouped.failure)
                is Refinement.Refined -> grouped.value
            }
        val references =
            when (val listed = callableReferences(summary.callableReferences, lines)) {
                is Refinement.Rejected -> return CallersOutcome.Stopped(listed.failure)
                is Refinement.Refined -> listed.value
            }
        return CallersOutcome.Reported(
            CallersReport.Complete(
                callers = placed.callers,
                result = result,
                proofModel = read.first.question.proofModel,
                excludedCallbackCalls = summary.excludedCallbackCalls.value,
                callableReferenceSites = references.sites,
                unlistedCallableReferences = references.unlisted,
            )
        )
    }

    private fun incomplete(
        request: CallersRequest,
        read: RetainedRows<CallersRowDocument>,
        gap: CallersGap,
    ): CallersOutcome {
        val result = retainedResult(read) ?: return CallersOutcome.Refused(CallersRefusalReason.RESULT_NOT_RETAINED)
        val summary =
            read.first.evidenceSummary ?: return CallersOutcome.Refused(CallersRefusalReason.EVIDENCE_SUMMARY_MISSING)
        val lines = CallersLines(files, pager)
        val placed =
            when (val grouped = callers(read.rows, lines)) {
                is Refinement.Rejected -> return CallersOutcome.Stopped(grouped.failure)
                is Refinement.Refined -> grouped.value
            }
        val references =
            when (val listed = callableReferences(summary.callableReferences, lines)) {
                is Refinement.Rejected -> return CallersOutcome.Stopped(listed.failure)
                is Refinement.Refined -> listed.value
            }
        return CallersOutcome.Reported(
            CallersReport.Incomplete(
                completeness = ReportCompleteness.of(gap, read.gaps()),
                callers = placed.callers,
                result = result,
                proofModel = read.first.question.proofModel,
                excludedCallbackCalls = summary.excludedCallbackCalls.value,
                callableReferenceSites = references.sites,
                unlistedCallableReferences = references.unlisted,
                sourceUses = sourceUses(request, placed.positions + references.positions),
                omissionSamples = summary.omissionSamples,
            )
        )
    }

    /**
     * The source uses in the same scope that no listed call or listed callable reference accounts for. Declared effect
     * sets do not change which source text uses the declaration, so the references query reads none. The uses include
     * callable references, so one that Kast neither credits nor lists stays a use without a proven caller. A list is
     * given only when Kast proves the references query complete: a page that leaves evidence deferred, failed or
     * omitted cannot claim to list every use.
     */
    private fun sourceUses(request: CallersRequest, accounted: Set<CallersPosition>): CallersSourceUses =
        when (
            val outcome =
                SitesCollector(tool, files)
                    .collect(SitesRequest(request.reference, request.domain, SitesCallableReferences.LISTED))
        ) {
            is SitesOutcome.Reported ->
                if (outcome.report.completeness.proven()) {
                    val (listed, open) = outcome.report.sites.partition { it.accountedBy(accounted) }
                    CallersSourceUses.Listed(open, listed.size)
                } else CallersSourceUses.NotComplete
            is SitesStop.Refused -> CallersSourceUses.Refused(outcome.reason)
            is SitesStop.Passed -> CallersSourceUses.NotComplete
        }

    /**
     * Each callable reference that Kast lists as uncredited, placed on its line from the workspace file. Kast gives
     * only the offset, so a file that cannot place it stops the report.
     */
    private fun callableReferences(
        references: QueryCallableReferences,
        lines: CallersLines,
    ): Refinement<CallersReferencesPlaced, SitesStop> {
        val sites = mutableListOf<CallersCallableReference>()
        val positions = HashSet<CallersPosition>()
        for (reference in references.listed.values) {
            val position =
                when (val placed = lines.place(reference.file.value, reference.start.value)) {
                    is Refinement.Rejected -> return placed
                    is Refinement.Refined -> placed.value
                }
            positions += position
            sites += CallersCallableReference(position.file, position.line, reference.reason)
        }
        return Refinement.Refined(
            CallersReferencesPlaced(sites, references.total.value - references.listed.values.size, positions)
        )
    }

    /** One entry per caller, in the order Kast first lists it, each with its calls on their source lines. */
    private fun callers(rows: List<CallersRowDocument>, lines: CallersLines): Refinement<CallersPlaced, SitesStop> {
        val grouped = LinkedHashMap<String, MutableList<CallersSite>>()
        val names = HashMap<String, String>()
        val positions = HashSet<CallersPosition>()
        for (row in rows) {
            val relation = row.relation
            val position =
                when (val placed = lines.place(relation.occurrence)) {
                    is Refinement.Rejected -> return placed
                    is Refinement.Refined -> placed.value
                }
            positions += position
            names.putIfAbsent(row.ref, relation.source.qualifiedIdentity ?: relation.source.name)
            grouped
                .getOrPut(row.ref) { mutableListOf() }
                .add(CallersSite(relation.occurrence.file, position.line, relation.attribution))
        }
        return Refinement.Refined(
            CallersPlaced(
                grouped.map { (ref, sites) -> CallersCaller(caller = names.getValue(ref), ref = ref, sites = sites) },
                positions,
            )
        )
    }

    private fun retainedResult(read: RetainedRows<CallersRowDocument>): String? =
        (read.first.retention as? QueryResultRetention.Retained)?.reference?.value
}

/** The proven rows of one callers query: complete, or with the gap that keeps the listing from being complete. */
internal sealed interface CallersListing<Row> {
    val read: RetainedRows<Row>

    data class Complete<Row>(override val read: RetainedRows<Row>) : CallersListing<Row>

    data class Incomplete<Row>(override val read: RetainedRows<Row>, val gap: CallersGap) : CallersListing<Row>
}

/** The gaps that the coverage and the evidence of the listing leave beside the gap that stopped it. */
internal fun RetainedRows<*>.gaps(): List<CompletenessGap> =
    pageGaps(
        exhaustive = first.coverage.exhaustive,
        failures = first.evidenceSummary?.failureCount?.value,
        omissions = first.evidenceSummary?.omissionCount?.value,
        evidenceComplete = evidenceComplete,
    )

/**
 * Every proven row of one callers query. A qualified page or deferred evidence leaves the listing incomplete. A
 * rejection whose completion is unproven is read from the rows that Kast retained for it. Any other rejection, and an
 * unproven completion that retained nothing, stops the read with the reply unchanged.
 */
internal fun <Row> RetainedPager.callersListing(
    action: CliAction,
    row: KSerializer<Row>,
): Refinement<CallersListing<Row>, SitesStop> =
    when (val read = read(action, CliOutput.Occurrences, row, PageAdmission.PARTIAL)) {
        is Refinement.Refined ->
            Refinement.Refined(
                when {
                    read.value.qualified -> CallersListing.Incomplete(read.value, read.value.first.partialGap())
                    !read.value.evidenceComplete -> CallersListing.Incomplete(read.value, CallersGap.EvidenceIncomplete)
                    else -> CallersListing.Complete(read.value)
                }
            )
        is Refinement.Rejected ->
            when (val stop = read.failure) {
                is SitesStop.Refused -> read
                is SitesStop.Passed -> unprovenListing(stop, row)
            }
    }

/**
 * The gap of a partial page. A run that accepts a partial answer gets its unproven completion as such a page, which
 * names the cause; any other partial page is not exhaustive.
 */
private fun SitesPageDocument<*>.partialGap(): CallersGap =
    when (val read = interpretation) {
        is SitesInterpretationDocument.EvidenceOnly -> CallersGap.Unproven(read.cause.type)
        SitesInterpretationDocument.QueryResult,
        SitesInterpretationDocument.SourceRelationships -> CallersGap.Qualified
    }

private fun <Row> RetainedPager.unprovenListing(
    stop: SitesStop.Passed,
    row: KSerializer<Row>,
): Refinement<CallersListing<Row>, SitesStop> {
    val rejection =
        (stop.reply as? ToolRpcReply.RejectedDocument)?.document?.let { document ->
            (decode(document, AffectedRejectedDocument.serializer(), SitesRefusalReason.PAGE_UNREADABLE)
                    as? Refinement.Refined)
                ?.value
                ?.rejection
        }
    val result = rejection?.let(::retainedCompletion)
    val cause = rejection?.let(::completionCause)
    return if (result == null || cause == null) Refinement.Rejected(stop)
    else
        when (val read = read(retainedCallersAction(result), CliOutput.Occurrences, row, PageAdmission.PARTIAL)) {
            is Refinement.Rejected -> read
            is Refinement.Refined ->
                Refinement.Refined(CallersListing.Incomplete(read.value, CallersGap.Unproven(cause)))
        }
}

private data class CallersPlaced(val callers: List<CallersCaller>, val positions: Set<CallersPosition>)

private data class CallersReferencesPlaced(
    val sites: List<CallersCallableReference>,
    val unlisted: Int,
    val positions: Set<CallersPosition>,
)

/** Where a call is: its file, its line, and its UTF-16 column when the workspace file placed it. */
private sealed interface CallersPosition {
    val file: String
    val line: Int

    data class Column(override val file: String, override val line: Int, val column: Int) : CallersPosition

    /** Kast placed the line from the candidate, so only the line is known. */
    data class Line(override val file: String, override val line: Int) : CallersPosition
}

/** A use is accounted for when a listed call is at its position, or on its line when Kast placed only the line. */
private fun SitesSite.accountedBy(proven: Set<CallersPosition>): Boolean =
    CallersPosition.Line(file, line) in proven ||
        (column?.let { CallersPosition.Column(file, line, it) in proven }
            ?: proven.any { it.file == file && it.line == line })

/** Places each call on its line from the workspace file, or from Kast when the file cannot place it. */
private class CallersLines(private val files: SitesFiles, private val pager: RetainedPager) {
    private val sources = HashMap<String, SitesSourceLines?>()

    fun place(occurrence: SitesOccurrenceDocument): Refinement<CallersPosition, SitesStop> {
        val source = sources.getOrPut(occurrence.file) { files.read(occurrence.file)?.let(SitesSourceLines::of) }
        val placed = source?.place(occurrence.range.startInclusive)
        if (placed != null)
            return Refinement.Refined(CallersPosition.Column(occurrence.file, placed.line, placed.column))
        return when (val line = pager.line(occurrence.candidateSelector)) {
            is Refinement.Rejected -> line
            is Refinement.Refined -> Refinement.Refined(CallersPosition.Line(occurrence.file, line.value))
        }
    }

    /** A position that Kast gives only as an offset, which only the workspace file can place. */
    fun place(file: String, offset: Int): Refinement<CallersPosition, SitesStop> {
        val source = sources.getOrPut(file) { files.read(file)?.let(SitesSourceLines::of) }
        val placed = source?.place(offset) ?: return refused(SitesRefusalReason.LINE_UNAVAILABLE)
        return Refinement.Refined(CallersPosition.Column(file, placed.line, placed.column))
    }
}

/** Kast's reason that the completion is unproven, or null when the detail does not name one. */
private fun completionCause(rejection: AffectedRejectionDocument) =
    (rejection.detail as? JsonObject)?.let { detail ->
        (decode(detail, CallersCompletionDetailDocument.serializer(), SitesRefusalReason.PAGE_UNREADABLE)
                as? Refinement.Refined)
            ?.value
            ?.cause
            ?.type
    }

/**
 * `query --ref R --relation callers --output occurrences [scope] [--declared-effects] [--accepted-completeness]
 * --retain` with the page budget.
 */
internal fun callersRunAction(request: CallersRequest): CliAction =
    CliAction.Run(
        source = CliSource.References(listOf(request.reference)),
        steps = listOf(CliExpandRelation(CliRelation.CALLERS, request.domain)),
        terminalStep = CliTerminal.Emit(CliOutput.Occurrences),
        retention = CliRetention.RETAIN,
        executionBudget = sitesBudget,
        declaredEffects = request.declaredEffects,
        acceptedCompleteness = request.acceptedCompleteness,
    )

/** `result read --ref RESULT --cursor 0 --output occurrences` with the page budget. */
internal fun retainedCallersAction(result: String): CliAction =
    CliAction.ReadResult(result, 0, null, CliOutput.Occurrences, sitesBudget)

/** No gap: exhaustive coverage, zero known failures and omissions, and all evidence read. */
private fun SitesCompleteness.proven(): Boolean = state == CompletenessState.COMPLETE
