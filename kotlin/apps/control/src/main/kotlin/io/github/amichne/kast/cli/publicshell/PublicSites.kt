package io.github.amichne.kast.cli.publicshell

import io.github.amichne.kast.cli.rpc.ToolRpcReply
import io.github.amichne.kast.kernel.Refinement
import io.github.amichne.kast.protocol.contract.QueryEvidenceWindowKind
import io.github.amichne.kast.protocol.contract.QueryResultCursor
import io.github.amichne.kast.protocol.contract.QueryResultRetention
import kotlinx.serialization.DeserializationStrategy
import kotlinx.serialization.SerializationException

/** Each page asks for at most this many bytes and rows, as the recipe shell did. */
internal const val SITES_PAGE_BYTES = 16_000_000L
internal const val SITES_PAGE_ROWS = 1000L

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

internal data class SitesRequest(
    /** An issued exact reference, copied unchanged; query admission owns its syntax. */
    val reference: String,
    val domain: CliSourceDomain?,
    val callableReferences: SitesCallableReferences = SitesCallableReferences.COUNTED,
    val accounting: SitesAccounting = SitesAccounting.OMITTED,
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
    data class Passed(val output: PublicPreparedOutput) : SitesStop
}

/**
 * The reference sites of one declaration: every page of one retained references query, its verdict settled on all of
 * its evidence, and each occurrence placed on its source line and classified.
 */
internal class SitesCollector(private val tool: SitesTool, private val files: SitesFiles) {
    fun collect(request: SitesRequest): SitesOutcome {
        val first =
            when (val read = page(firstAction(request))) {
                is Refinement.Rejected -> return read.failure
                is Refinement.Refined -> read.value
            }
        val retained = (first.retention as? QueryResultRetention.Retained)?.reference?.value
        val rows =
            when (val read = rows(first, retained)) {
                is Refinement.Rejected -> return read.failure
                is Refinement.Refined -> read.value
            }
        val verdict =
            when (val read = settle(first.verdict(), retained)) {
                is Refinement.Rejected -> return read.failure
                is Refinement.Refined -> read.value
            }
        return when (val classified = SitesClassification(request, files, ::sourceLine).classify(rows)) {
            is Refinement.Rejected -> classified.failure
            is Refinement.Refined -> SitesOutcome.Reported(classified.value.report(verdict, request.accounting))
        }
    }

    private fun rows(
        first: SitesPageDocument,
        retained: String?,
    ): Refinement<List<SitesRowDocument>, SitesStop> {
        var cursor = first.nextCursor ?: return Refinement.Refined(first.items)
        if (retained == null) return refused(SitesRefusalReason.PAGES_NOT_RETAINED)
        val rows = first.items.toMutableList()
        while (true) {
            val next =
                when (val read = page(rowsAction(retained, cursor))) {
                    is Refinement.Rejected -> return read
                    is Refinement.Refined -> read.value
                }
            rows += next.items
            val following = next.nextCursor ?: return Refinement.Refined(rows)
            if (following.value <= cursor.value) return refused(SitesRefusalReason.ROW_CURSOR_STALLED)
            cursor = following
        }
    }

    /**
     * A first page presents only the evidence that fits beside its rows. Read a retained result's evidence from
     * position 0, after its last row; evidence stays incomplete when a page defers an entry.
     */
    private fun settle(verdict: SitesVerdict, retained: String?): Refinement<SitesVerdict, SitesStop> {
        if (verdict.evidenceComplete || retained == null) return Refinement.Refined(verdict)
        var position = 0
        while (true) {
            val evidence =
                when (val read = page(evidenceAction(retained, verdict.total, position))) {
                    is Refinement.Rejected -> return read
                    is Refinement.Refined -> read.value
                }
            if (evidence.deferredEvidence.isNotEmpty()) return Refinement.Refined(verdict)
            val window = evidence.evidenceWindow
            when (window?.type ?: QueryEvidenceWindowKind.FINAL) {
                QueryEvidenceWindowKind.FINAL -> return Refinement.Refined(verdict.copy(evidenceComplete = true))
                QueryEvidenceWindowKind.DEFERRED_DETAIL -> return Refinement.Refined(verdict)
                QueryEvidenceWindowKind.MORE -> {
                    val end = checkNotNull(window).end.value
                    if (end <= position) return refused(SitesRefusalReason.EVIDENCE_CURSOR_STALLED)
                    position = end
                }
            }
        }
    }

    /** Kast's own line for an occurrence the file cannot place. */
    private fun sourceLine(candidate: String): Refinement<Int, SitesStop> =
        when (
            val read =
                complete(sourceAction(candidate), SitesSourceDocument.serializer(), SitesRefusalReason.LINE_UNAVAILABLE)
        ) {
            is Refinement.Rejected -> read
            is Refinement.Refined ->
                read.value.text.lines.startInclusive.let { line ->
                    if (line > 0) Refinement.Refined(line) else refused(SitesRefusalReason.LINE_UNAVAILABLE)
                }
        }

    private fun page(action: CliAction): Refinement<SitesPageDocument, SitesStop> =
        complete(action, SitesPageDocument.serializer(), SitesRefusalReason.PAGE_UNREADABLE)

    private fun <Document> complete(
        action: CliAction,
        deserializer: DeserializationStrategy<Document>,
        unreadable: SitesRefusalReason,
    ): Refinement<Document, SitesStop> {
        val exchange = tool.call(action)
        val reply = exchange.reply
        if (exchange.prepared.exit != PublicShellExit.COMPLETE || reply !is ToolRpcReply.Complete)
            return Refinement.Rejected(SitesStop.Passed(exchange.prepared))
        return try {
            Refinement.Refined(sitesPageJson.decodeFromJsonElement(deserializer, reply.document))
        } catch (_: SerializationException) {
            refused(unreadable)
        } catch (_: IllegalArgumentException) {
            refused(unreadable)
        }
    }
}

internal fun refused(reason: SitesRefusalReason): Refinement<Nothing, SitesStop> =
    Refinement.Rejected(SitesStop.Refused(reason))

private fun SitesPageDocument.verdict(): SitesVerdict =
    SitesVerdict(
        type = SitesReplyType.COMPLETE,
        status = status,
        exhaustive = coverage.exhaustive,
        failures = evidenceSummary?.failureCount?.value,
        omissions = evidenceSummary?.omissionCount?.value,
        total = rowWindow?.total?.value ?: items.size,
        excludedCallbackCalls = evidenceSummary?.excludedCallbackCalls?.value ?: 0,
        completion = question.completion,
        evidenceComplete =
            (evidenceWindow?.type ?: QueryEvidenceWindowKind.FINAL) == QueryEvidenceWindowKind.FINAL &&
                deferredEvidence.isEmpty(),
    )

private val sitesBudget = CliBudget(maxResults = SITES_PAGE_ROWS, maxReturnedBytes = SITES_PAGE_BYTES)

/** `query --ref R --relation references --output occurrences [scope] --retain` with the page budget. */
internal fun firstAction(request: SitesRequest): CliAction =
    CliAction.Run(
        source = CliSource.References(listOf(request.reference)),
        steps = listOf(CliExpandRelation(CliRelation.REFERENCES, request.domain)),
        terminalStep = CliTerminal.Emit(CliOutput.Occurrences),
        retention = CliRetention.RETAIN,
        executionBudget = sitesBudget,
    )

/** `result read --ref RESULT --cursor N --output occurrences` with the page budget. */
internal fun rowsAction(result: String, cursor: QueryResultCursor): CliAction =
    CliAction.ReadResult(result, cursor.value.toLong(), null, CliOutput.Occurrences, sitesBudget)

/** The evidence after every row, from [position]: only a byte budget applies. */
internal fun evidenceAction(result: String, rows: Int, position: Int): CliAction =
    CliAction.ReadResult(
        result,
        rows.toLong(),
        position.toLong(),
        CliOutput.Occurrences,
        CliBudget(maxReturnedBytes = SITES_PAGE_BYTES),
    )

/** `source read --ref CANDIDATE` with the default region. */
internal fun sourceAction(candidate: String): CliAction = CliAction.ReadSource(candidate, null, null, null)
