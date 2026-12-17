package io.github.amichne.kast.cli.publicshell

import io.github.amichne.kast.cli.rpc.ToolRpcReply
import io.github.amichne.kast.kernel.Refinement
import io.github.amichne.kast.protocol.contract.QueryDeclaredEffectSetsDocument
import io.github.amichne.kast.protocol.contract.QueryResultRetention
import kotlinx.serialization.json.JsonObject

internal data class CallersRequest(
    /** An issued exact reference, copied unchanged; query admission owns its syntax. */
    val reference: String,
    /** The relation scope of the callers query, and of the source uses that an incomplete answer lists. */
    val domain: CliSourceDomain?,
    /** The declared effect sets of the callers query. The source uses read no declared effect. */
    val declaredEffects: QueryDeclaredEffectSetsDocument?,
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
        when (
            val read =
                pager.read(
                    callersRunAction(request),
                    CliOutput.Occurrences,
                    CallersRowDocument.serializer(),
                    PageAdmission.PARTIAL,
                )
        ) {
            is Refinement.Refined ->
                when {
                    read.value.qualified -> incomplete(request, read.value, CallersGap.Qualified)
                    !read.value.evidenceComplete -> incomplete(request, read.value, CallersGap.EvidenceIncomplete)
                    else -> complete(read.value)
                }
            is Refinement.Rejected ->
                when (val stop = read.failure) {
                    is SitesStop.Refused -> CallersOutcome.Stopped(stop)
                    is SitesStop.Passed -> unproven(request, stop)
                }
        }

    private fun complete(read: RetainedRows<CallersRowDocument>): CallersOutcome {
        val result = retainedResult(read) ?: return CallersOutcome.Refused(CallersRefusalReason.RESULT_NOT_RETAINED)
        return when (val callers = callers(read.rows)) {
            is Refinement.Rejected -> CallersOutcome.Stopped(callers.failure)
            is Refinement.Refined ->
                CallersOutcome.Reported(
                    CallersReport.Complete(
                        callers = callers.value.callers,
                        result = result,
                        completion = read.first.question.completion,
                        excludedCallbackCalls = read.first.excludedCallbackCalls(),
                    )
                )
        }
    }

    /**
     * A rejection whose completion is unproven retains the callers that Kast proved. Any other rejection, and an
     * unproven completion that retained nothing, passes through unchanged.
     */
    private fun unproven(request: CallersRequest, stop: SitesStop.Passed): CallersOutcome {
        val document = (stop.reply as? ToolRpcReply.RejectedDocument)?.document ?: return CallersOutcome.Stopped(stop)
        val rejection =
            (decode(document, AffectedRejectedDocument.serializer(), SitesRefusalReason.PAGE_UNREADABLE)
                    as? Refinement.Refined)
                ?.value
                ?.rejection ?: return CallersOutcome.Stopped(stop)
        val result = retainedCompletion(rejection) ?: return CallersOutcome.Stopped(stop)
        val cause = completionCause(rejection) ?: return CallersOutcome.Stopped(stop)
        return when (
            val read =
                pager.read(
                    retainedCallersAction(result),
                    CliOutput.Occurrences,
                    CallersRowDocument.serializer(),
                    PageAdmission.PARTIAL,
                )
        ) {
            is Refinement.Rejected -> CallersOutcome.Stopped(read.failure)
            is Refinement.Refined -> incomplete(request, read.value, CallersGap.Unproven(cause))
        }
    }

    private fun incomplete(
        request: CallersRequest,
        read: RetainedRows<CallersRowDocument>,
        gap: CallersGap,
    ): CallersOutcome {
        val result = retainedResult(read) ?: return CallersOutcome.Refused(CallersRefusalReason.RESULT_NOT_RETAINED)
        val placed =
            when (val grouped = callers(read.rows)) {
                is Refinement.Rejected -> return CallersOutcome.Stopped(grouped.failure)
                is Refinement.Refined -> grouped.value
            }
        return CallersOutcome.Reported(
            CallersReport.Incomplete(
                gap = gap,
                callers = placed.callers,
                result = result,
                completion = read.first.question.completion,
                excludedCallbackCalls = read.first.excludedCallbackCalls(),
                sourceUses = sourceUses(request, placed.positions),
            )
        )
    }

    /**
     * The source uses in the same scope that no listed caller accounts for. Declared effect sets do not change which
     * source text uses the declaration, so the references query reads none. A list is given only when Kast proves the
     * references query complete: a page that leaves evidence deferred, failed or omitted cannot claim to list every
     * use.
     */
    private fun sourceUses(request: CallersRequest, proven: Set<CallersPosition>): CallersSourceUses =
        when (val outcome = SitesCollector(tool, files).collect(SitesRequest(request.reference, request.domain))) {
            is SitesOutcome.Reported ->
                if (outcome.report.completeness.proven()) {
                    val (accounted, open) = outcome.report.sites.partition { it.accountedBy(proven) }
                    CallersSourceUses.Listed(open, accounted.size, outcome.report.callableReferences)
                } else CallersSourceUses.NotComplete
            is SitesStop.Refused -> CallersSourceUses.Refused(outcome.reason)
            is SitesStop.Passed -> CallersSourceUses.NotComplete
        }

    /** One entry per caller, in the order Kast first lists it, each with its calls on their source lines. */
    private fun callers(rows: List<CallersRowDocument>): Refinement<CallersPlaced, SitesStop> {
        val lines = CallersLines(files, pager)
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

private data class CallersPlaced(val callers: List<CallersCaller>, val positions: Set<CallersPosition>)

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
}

private fun SitesPageDocument<*>.excludedCallbackCalls(): Int = evidenceSummary?.excludedCallbackCalls?.value ?: 0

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
 * `query --ref R --relation callers --output occurrences [scope] [--declared-effects] --retain` with the page budget.
 */
internal fun callersRunAction(request: CallersRequest): CliAction =
    CliAction.Run(
        source = CliSource.References(listOf(request.reference)),
        steps = listOf(CliExpandRelation(CliRelation.CALLERS, request.domain)),
        terminalStep = CliTerminal.Emit(CliOutput.Occurrences),
        retention = CliRetention.RETAIN,
        executionBudget = sitesBudget,
        declaredEffects = request.declaredEffects,
    )

/** `result read --ref RESULT --cursor 0 --output occurrences` with the page budget. */
internal fun retainedCallersAction(result: String): CliAction =
    CliAction.ReadResult(result, 0, null, CliOutput.Occurrences, sitesBudget)

/** Exhaustive coverage, no failure or omission, and all evidence read, as [SitesPageDocument.proven] requires. */
private fun SitesCompleteness.proven(): Boolean =
    exhaustive && (failures ?: 0) == 0 && (omissions ?: 0) == 0 && evidenceComplete
