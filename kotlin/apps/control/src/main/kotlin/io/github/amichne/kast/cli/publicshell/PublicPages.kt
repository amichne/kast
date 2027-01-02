package io.github.amichne.kast.cli.publicshell

import io.github.amichne.kast.cli.rpc.ToolRpcReply
import io.github.amichne.kast.kernel.Refinement
import io.github.amichne.kast.protocol.contract.QueryEvidenceWindowKind
import io.github.amichne.kast.protocol.contract.QueryResultCursor
import io.github.amichne.kast.protocol.contract.QueryResultRetention
import kotlinx.serialization.DeserializationStrategy
import kotlinx.serialization.KSerializer
import kotlinx.serialization.SerializationException
import kotlinx.serialization.json.JsonObject

/** Which replies a paged read admits. */
internal enum class PageAdmission {
    /** Only complete replies. Any other reply stops the read and is passed through unchanged. */
    COMPLETE,

    /**
     * Also qualified replies: their rows are proven, but their coverage is not. Only a caller that reports the
     * qualification itself may admit them.
     */
    PARTIAL,
}

/** Every row of one retained read, its first page and what its pages prove. */
internal data class RetainedRows<Row>(
    val first: SitesPageDocument<Row>,
    val rows: List<Row>,
    /** True when a page was qualified; its evidence is then not read. */
    val qualified: Boolean,
    /** True when every evidence entry was read and no page deferred one. */
    val evidenceComplete: Boolean,
)

/** One decoded document and whether its reply was qualified. */
private data class Admitted<Document>(val document: Document, val qualified: Boolean)

/**
 * Reads every page of one retained result. The row cursor must advance on every page, and so must the evidence cursor.
 * A first page presents only the evidence that fits beside its rows, so the evidence of a complete read is read from
 * position 0, after its last row.
 */
internal class RetainedPager(private val tool: SitesTool) {
    fun <Row> read(
        action: CliAction,
        output: CliOutput,
        row: KSerializer<Row>,
        admission: PageAdmission,
    ): Refinement<RetainedRows<Row>, SitesStop> {
        val serializer = SitesPageDocument.serializer(row)
        val first =
            when (val read = page(action, serializer, admission)) {
                is Refinement.Rejected -> return read
                is Refinement.Refined -> read.value
            }
        val retained = (first.document.retention as? QueryResultRetention.Retained)?.reference?.value
        var qualified = first.qualified
        val rows = first.document.items.toMutableList()
        var cursor = first.document.nextCursor
        while (cursor != null) {
            if (retained == null) return refused(SitesRefusalReason.PAGES_NOT_RETAINED)
            val next =
                when (val read = page(rowsAction(retained, cursor, output), serializer, admission)) {
                    is Refinement.Rejected -> return read
                    is Refinement.Refined -> read.value
                }
            qualified = qualified || next.qualified
            rows += next.document.items
            val following = next.document.nextCursor
            if (following != null && following.value <= cursor.value)
                return refused(SitesRefusalReason.ROW_CURSOR_STALLED)
            cursor = following
        }
        // A partial answer stays partial, so its evidence is not read further: the first page says whether it is all
        // there.
        if (qualified)
            return Refinement.Refined(
                RetainedRows(first.document, rows, qualified = true, first.document.evidenceComplete())
            )
        val settled =
            when (val read = settle(first.document, retained, output, serializer)) {
                is Refinement.Rejected -> return read
                is Refinement.Refined -> read.value
            }
        return Refinement.Refined(RetainedRows(first.document, rows, qualified = false, settled))
    }

    /** The first page of one read, without its following pages or evidence: a caller that prints part of a result. */
    fun <Row> first(
        action: CliAction,
        row: KSerializer<Row>,
        admission: PageAdmission,
    ): Refinement<SitesPageDocument<Row>, SitesStop> =
        when (val read = page(action, SitesPageDocument.serializer(row), admission)) {
            is Refinement.Rejected -> read
            is Refinement.Refined -> Refinement.Refined(read.value.document)
        }

    /** Kast's own line for a candidate or an exact reference that a file cannot place. */
    fun line(reference: String): Refinement<Int, SitesStop> =
        when (
            val read =
                admitted(
                    sourceAction(reference),
                    SitesSourceDocument.serializer(),
                    SitesRefusalReason.LINE_UNAVAILABLE,
                    PageAdmission.COMPLETE,
                )
        ) {
            is Refinement.Rejected -> read
            is Refinement.Refined ->
                read.value.document.text.lines.startInclusive.let { line ->
                    if (line > 0) Refinement.Refined(line) else refused(SitesRefusalReason.LINE_UNAVAILABLE)
                }
        }

    private fun <Row> settle(
        first: SitesPageDocument<Row>,
        retained: String?,
        output: CliOutput,
        serializer: KSerializer<SitesPageDocument<Row>>,
    ): Refinement<Boolean, SitesStop> {
        if (first.evidenceComplete() || retained == null) return Refinement.Refined(first.evidenceComplete())
        val total = first.rowWindow?.total?.value ?: first.items.size
        var position = 0
        while (true) {
            val evidence =
                when (
                    val read =
                        page(evidenceAction(retained, total, position, output), serializer, PageAdmission.COMPLETE)
                ) {
                    is Refinement.Rejected -> return read
                    is Refinement.Refined -> read.value.document
                }
            if (evidence.deferredEvidence.isNotEmpty()) return Refinement.Refined(false)
            val window = evidence.evidenceWindow
            when (window?.type ?: QueryEvidenceWindowKind.FINAL) {
                QueryEvidenceWindowKind.FINAL -> return Refinement.Refined(true)
                QueryEvidenceWindowKind.DEFERRED_DETAIL -> return Refinement.Refined(false)
                QueryEvidenceWindowKind.MORE -> {
                    val end = checkNotNull(window).end.value
                    if (end <= position) return refused(SitesRefusalReason.EVIDENCE_CURSOR_STALLED)
                    position = end
                }
            }
        }
    }

    /** A page whose status agrees with its reply: complete or, where admitted, qualified. */
    private fun <Row> page(
        action: CliAction,
        serializer: KSerializer<SitesPageDocument<Row>>,
        admission: PageAdmission,
    ): Refinement<Admitted<SitesPageDocument<Row>>, SitesStop> =
        when (val read = admitted(action, serializer, SitesRefusalReason.PAGE_UNREADABLE, admission)) {
            is Refinement.Rejected -> read
            is Refinement.Refined ->
                if ((read.value.document.status == SitesPageStatus.PARTIAL) == read.value.qualified) read
                else refused(SitesRefusalReason.PAGE_UNREADABLE)
        }

    private fun <Document> admitted(
        action: CliAction,
        deserializer: DeserializationStrategy<Document>,
        unreadable: SitesRefusalReason,
        admission: PageAdmission,
    ): Refinement<Admitted<Document>, SitesStop> {
        val exchange = tool.call(action)
        val exit = exchange.prepared.exit
        val (document, qualified) =
            when (val reply = exchange.reply) {
                is ToolRpcReply.Complete -> if (exit == PublicShellExit.COMPLETE) reply.document to false else null
                is ToolRpcReply.Qualified ->
                    if (admission == PageAdmission.PARTIAL && exit == PublicShellExit.SEMANTIC) reply.document to true
                    else null
                is ToolRpcReply.Catalog,
                is ToolRpcReply.Rejected,
                is ToolRpcReply.RejectedDocument -> null
            } ?: return Refinement.Rejected(SitesStop.Passed(exchange.prepared, exchange.reply))
        return when (val decoded = decode(document, deserializer, unreadable)) {
            is Refinement.Rejected -> decoded
            is Refinement.Refined -> Refinement.Refined(Admitted(decoded.value, qualified))
        }
    }
}

/** A published document decoded as its contract type; a field that does not decode fails closed. */
internal fun <Document> decode(
    document: JsonObject,
    deserializer: DeserializationStrategy<Document>,
    unreadable: SitesRefusalReason,
): Refinement<Document, SitesStop> =
    try {
        Refinement.Refined(sitesPageJson.decodeFromJsonElement(deserializer, document))
    } catch (_: SerializationException) {
        refused(unreadable)
    } catch (_: IllegalArgumentException) {
        refused(unreadable)
    }

internal fun refused(reason: SitesRefusalReason): Refinement<Nothing, SitesStop> =
    Refinement.Rejected(SitesStop.Refused(reason))

internal fun SitesPageDocument<*>.evidenceComplete(): Boolean =
    (evidenceWindow?.type ?: QueryEvidenceWindowKind.FINAL) == QueryEvidenceWindowKind.FINAL &&
        deferredEvidence.isEmpty()

/** Each page asks for at most this many bytes and rows, as the recipe shell did. */
internal const val SITES_PAGE_BYTES = 16_000_000L
internal const val SITES_PAGE_ROWS = 1000L

internal val sitesBudget = CliBudget(maxResults = SITES_PAGE_ROWS, maxReturnedBytes = SITES_PAGE_BYTES)

/** `result read --ref RESULT --cursor N --output OUTPUT` with the page budget. */
internal fun rowsAction(
    result: String,
    cursor: QueryResultCursor,
    output: CliOutput = CliOutput.Occurrences,
): CliAction = CliAction.ReadResult(result, cursor.value.toLong(), null, output, sitesBudget)

/** The evidence after every row, from [position]: only a byte budget applies. */
internal fun evidenceAction(
    result: String,
    rows: Int,
    position: Int,
    output: CliOutput = CliOutput.Occurrences,
): CliAction =
    CliAction.ReadResult(
        result,
        rows.toLong(),
        position.toLong(),
        output,
        CliBudget(maxReturnedBytes = SITES_PAGE_BYTES),
    )

/** `source read --ref REF` with the default region. */
internal fun sourceAction(reference: String): CliAction = CliAction.ReadSource(reference, null, null, null)
