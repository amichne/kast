package io.github.amichne.kast.cli.publicshell

import io.github.amichne.kast.cli.rpc.ToolRpcReply
import io.github.amichne.kast.kernel.Refinement
import io.github.amichne.kast.protocol.contract.ImpactWitnessSectionDocument
import io.github.amichne.kast.protocol.contract.QueryDeclaredEffectSetsDocument
import io.github.amichne.kast.protocol.contract.QueryImpactFlowDocument
import io.github.amichne.kast.protocol.contract.QueryImpactProducerDocument
import io.github.amichne.kast.protocol.contract.QueryOccurrenceProducerDocument
import io.github.amichne.kast.protocol.contract.QueryProducerSeedUnavailableDocument
import io.github.amichne.kast.protocol.contract.QueryResultRetention
import kotlinx.serialization.json.JsonObject

/** The position of one seeded callers row, counted from 1 in the order Kast lists the rows. */
@JvmInline
internal value class ImpactSeedIndex private constructor(val position: Int) {
    companion object {
        val FIRST = ImpactSeedIndex(1)

        /** A decimal position from 1, without a sign or a leading zero. */
        fun parse(raw: String): Refinement<ImpactSeedIndex, PublicCliArgumentFailure> {
            val digits = raw.isNotEmpty() && raw.first() != '0' && raw.all { it in '0'..'9' }
            val position = raw.takeIf { digits }?.toIntOrNull()
            return if (position == null) Refinement.Rejected(PublicCliArgumentFailure.INVALID_VALUE)
            else Refinement.Refined(ImpactSeedIndex(position))
        }
    }
}

internal data class ImpactRequest(
    /** An issued exact reference, copied unchanged; query admission owns its syntax. */
    val reference: String,
    val seed: ImpactSeedIndex,
    val flow: QueryImpactFlowDocument,
    /** The relation scope of the callers query. The impact run reads no relation scope. */
    val domain: CliSourceDomain?,
    /**
     * The declared effect sets of the callers query. Impact value flow reads no declared effect, so a selection on the
     * run would only load the sets and name them in the completion basis of an answer that no rule changed.
     */
    val declaredEffects: QueryDeclaredEffectSetsDocument?,
    /**
     * The answer that the callers query and the run accept. A partial callers listing still supplies the seeds it
     * confirms, and a partial run keeps its confirmed paths and findings. Neither proves that a path is absent.
     */
    val acceptedCompleteness: CliAcceptedCompleteness = CliAcceptedCompleteness.COMPLETE,
)

/** How one impact command ends. Each outcome names its own exit status. */
internal sealed interface ImpactOutcome {
    /** Every path of the run is proven. */
    data class Traced(val report: ImpactTracedReport) : ImpactOutcome

    /** The run is not proven complete; the report counts where each retained path stops. */
    data class Qualified(val report: ImpactQualifiedReport, val exit: PublicShellExit) : ImpactOutcome

    /** No proven callers row at the selected position carries a seed. */
    data class Unseeded(val refusal: ImpactSeedRefusal) : ImpactOutcome

    data class Refused(val reason: ImpactRefusalReason) : ImpactOutcome

    /** A page read stopped: a page refusal, or a reply printed unchanged with its exit status. */
    data class Stopped(val stop: SitesStop) : ImpactOutcome
}

/**
 * A value impact investigation from one call of a declaration: the callers query issues a producer seed for each Kotlin
 * call that produces a value, the selected seed starts one retained impact run, and a run that is not proven complete
 * is summarized from its retained findings. A seed is a call expression, so following its value needs no proof of who
 * calls the declaration: a callers listing that Kast did not prove complete still supplies the seeds it proves, and
 * every report names that gap.
 */
internal class ImpactCollector(private val tool: SitesTool) {
    private val pager = RetainedPager(tool)

    fun collect(request: ImpactRequest): ImpactOutcome {
        val listing =
            when (val read = pager.callersListing(callersAction(request), ImpactCallerRow.serializer())) {
                is Refinement.Rejected -> return ImpactOutcome.Stopped(read.failure)
                is Refinement.Refined -> read.value
            }
        val producers =
            listing.read.rows.map { row ->
                when (val producer = row.producer()) {
                    is Refinement.Rejected -> return ImpactOutcome.Refused(producer.failure)
                    is Refinement.Refined -> producer.value
                }
            }
        val seeds = producers.filterIsInstance<QueryOccurrenceProducerDocument.Seed>()
        val seedListing = listing.seedListing()
        val seed =
            seeds.getOrNull(request.seed.position - 1)
                ?: return ImpactOutcome.Unseeded(ImpactSeedRefusal.of(producers, seeds.size, seedListing))
        return run(runAction(request, seed.seed), seedListing)
    }

    private fun run(action: CliAction, listing: ImpactSeedListing): ImpactOutcome {
        val exchange = tool.call(action)
        val exit = exchange.prepared.exit
        val passed = ImpactOutcome.Stopped(SitesStop.Passed(exchange.prepared, exchange.reply))
        return when (val reply = exchange.reply) {
            is ToolRpcReply.Complete ->
                if (exit == PublicShellExit.COMPLETE) traced(reply.document, listing) else passed
            is ToolRpcReply.Qualified ->
                if (exit == PublicShellExit.SEMANTIC)
                    retainedPaths(reply.document)?.let { qualified(it.result, exit, listing, it.shown, it.shown.gaps) }
                        ?: passed
                else passed
            // An unproven completion retains its proven paths; summarize them as a qualified run.
            is ToolRpcReply.RejectedDocument ->
                retainedEvidence(reply.document)?.let { unproven(it, exit, listing) } ?: passed
            is ToolRpcReply.Rejected,
            is ToolRpcReply.Catalog -> passed
        }
    }

    private fun traced(document: JsonObject, listing: ImpactSeedListing): ImpactOutcome {
        val page =
            when (
                val decoded =
                    decode(
                        document,
                        SitesPageDocument.serializer(ImpactPathRow.serializer()),
                        SitesRefusalReason.PAGE_UNREADABLE,
                    )
            ) {
                is Refinement.Rejected -> return ImpactOutcome.Stopped(decoded.failure)
                is Refinement.Refined -> decoded.value
            }
        if (page.status != SitesPageStatus.COMPLETE)
            return ImpactOutcome.Stopped(SitesStop.Refused(SitesRefusalReason.PAGE_UNREADABLE))
        val result =
            (page.retention as? QueryResultRetention.Retained)?.reference?.value
                ?: return ImpactOutcome.Refused(ImpactRefusalReason.RESULT_NOT_RETAINED)
        val shown =
            ImpactPathsShown.of(page)
                ?: return ImpactOutcome.Stopped(SitesStop.Refused(SitesRefusalReason.PAGE_UNREADABLE))
        return ImpactOutcome.Traced(
            ImpactTracedReport(
                paths = page.rowWindow?.total?.value ?: page.items.size,
                result = result,
                live = shown.live,
                seedListing = listing,
                valuePaths = shown.paths,
                valuePathsLeft = shown.left,
            )
        )
    }

    /**
     * The retained result of a qualified run and its proven paths, or null when the run retained none or names a stated
     * basis that it does not state.
     */
    private fun retainedPaths(document: JsonObject): RetainedPaths? =
        when (
            val decoded =
                decode(
                    document,
                    SitesPageDocument.serializer(ImpactPathRow.serializer()),
                    SitesRefusalReason.PAGE_UNREADABLE,
                )
        ) {
            is Refinement.Rejected -> null
            is Refinement.Refined ->
                (decoded.value.retention as? QueryResultRetention.Retained)?.reference?.value?.let { result ->
                    ImpactPathsShown.of(decoded.value)?.let { RetainedPaths(result, it) }
                }
        }

    /** An unproven completion presents no path; its first retained page of proven paths is read. */
    private fun unproven(result: String, exit: PublicShellExit, listing: ImpactSeedListing): ImpactOutcome =
        when (val page = pager.first(pathsAction(result), ImpactPathRow.serializer(), PageAdmission.PARTIAL)) {
            is Refinement.Rejected -> ImpactOutcome.Stopped(page.failure)
            is Refinement.Refined ->
                ImpactPathsShown.of(page.value)?.let {
                    qualified(result, exit, listing, it, it.gaps + CompletenessGap.COMPLETION_UNPROVEN)
                } ?: ImpactOutcome.Stopped(SitesStop.Refused(SitesRefusalReason.PAGE_UNREADABLE))
        }

    /** The retained result of an unproven completion, or null for any other rejection. */
    private fun retainedEvidence(document: JsonObject): String? =
        (decode(document, AffectedRejectedDocument.serializer(), SitesRefusalReason.PAGE_UNREADABLE)
                as? Refinement.Refined)
            ?.value
            ?.rejection
            ?.let(::retainedCompletion)

    private fun qualified(
        result: String,
        exit: PublicShellExit,
        listing: ImpactSeedListing,
        shown: ImpactPathsShown,
        gaps: List<CompletenessGap>,
    ): ImpactOutcome =
        when (
            val read =
                pager.read(
                    findingsAction(result),
                    findingsOutput,
                    ImpactFindingRow.serializer(),
                    PageAdmission.PARTIAL,
                )
        ) {
            is Refinement.Rejected -> ImpactOutcome.Stopped(read.failure)
            is Refinement.Refined ->
                ImpactOutcome.Qualified(
                    ImpactQualifiedReport(
                        // A partial reply that names no gap of its own still does not prove every path.
                        completeness =
                            ImpactPartialCompleteness(
                                gaps = gaps.distinct().ifEmpty { listOf(CompletenessGap.NOT_EXHAUSTIVE) }
                            ),
                        result = result,
                        live = shown.live,
                        frontiers = frontiers(read.value.rows),
                        seedListing = listing,
                        valuePaths = shown.paths,
                        valuePathsLeft = shown.left,
                    ),
                    exit,
                )
        }
}

private data class RetainedPaths(val result: String, val shown: ImpactPathsShown)

/** Each place a path stops, once, with the number of paths that stop there, in the order of its name. */
private fun frontiers(rows: List<ImpactFindingRow>): List<ImpactFrontierCount> =
    rows
        .map { it.terminal.frontier() }
        .groupingBy { it }
        .eachCount()
        .toSortedMap()
        .map { (frontier, count) -> ImpactFrontierCount(frontier, count) }

/** Whether the callers listing that numbers the seeds is proven complete. */
private fun CallersListing<*>.seedListing(): ImpactSeedListing =
    when (this) {
        is CallersListing.Complete -> ImpactSeedListing.Complete
        is CallersListing.Incomplete -> ImpactSeedListing.Incomplete(gap)
    }

/** What a callers row says about the value its call produces. A row cannot name a seed and a reason for none. */
private fun ImpactCallerRow.producer(): Refinement<QueryOccurrenceProducerDocument, ImpactRefusalReason> =
    when (this) {
        is ImpactCallerRow.Occurrence ->
            when {
                producerSeed != null && producerSeedUnavailable != null ->
                    Refinement.Rejected(ImpactRefusalReason.SEED_CONTRADICTED)
                producerSeed != null -> Refinement.Refined(QueryOccurrenceProducerDocument.Seed(producerSeed))
                producerSeedUnavailable != null ->
                    Refinement.Refined(QueryOccurrenceProducerDocument.Unavailable(producerSeedUnavailable))
                else -> Refinement.Refined(QueryOccurrenceProducerDocument.None)
            }
    }

/** Every reason Kast gave for a call without a seed, each once with its count, in the order the contract declares. */
internal fun unavailableCauses(producers: List<QueryOccurrenceProducerDocument>): List<ImpactSeedCause> {
    val counts =
        producers.filterIsInstance<QueryOccurrenceProducerDocument.Unavailable>().groupingBy { it.reason }.eachCount()
    return QueryProducerSeedUnavailableDocument.entries.mapNotNull { cause ->
        counts[cause]?.let { ImpactSeedCause(cause, it) }
    }
}

/**
 * `query --ref R --relation callers --output occurrences [scope] [--declared-effects] [--accepted-completeness]
 * --retain` with the page budget.
 */
internal fun callersAction(request: ImpactRequest): CliAction =
    CliAction.Run(
        source = CliSource.References(listOf(request.reference)),
        steps = listOf(CliExpandRelation(CliRelation.CALLERS, request.domain)),
        terminalStep = CliTerminal.Emit(CliOutput.Occurrences),
        retention = CliRetention.RETAIN,
        executionBudget = sitesBudget,
        declaredEffects = request.declaredEffects,
        acceptedCompleteness = request.acceptedCompleteness,
    )

/**
 * `query --impact-seed SEED --flow FLOW --output value-paths [--accepted-completeness] --retain` with the byte budget
 * of a page.
 */
internal fun runAction(request: ImpactRequest, seed: QueryImpactProducerDocument): CliAction =
    CliAction.Run(
        source = CliSource.Impact(listOf(seed), flow = request.flow),
        steps = null,
        terminalStep = CliTerminal.Emit(CliOutput.ValuePaths),
        retention = CliRetention.RETAIN,
        executionBudget = CliBudget(maxReturnedBytes = SITES_PAGE_BYTES),
        acceptedCompleteness = request.acceptedCompleteness,
    )

/** `result read --ref RESULT --output value-paths` with a byte budget and at most the paths a report prints. */
internal fun pathsAction(result: String): CliAction =
    CliAction.ReadResult(
        result,
        0,
        null,
        CliOutput.ValuePaths,
        CliBudget(maxResults = IMPACT_PATHS_SHOWN.toLong(), maxReturnedBytes = SITES_PAGE_BYTES),
    )

private val findingsOutput = CliOutput.Witness(ImpactWitnessSectionDocument.FINDINGS)

/** `result read --ref RESULT --output impact-witness:findings` with the page budget. */
internal fun findingsAction(result: String): CliAction =
    CliAction.ReadResult(result, null, null, findingsOutput, sitesBudget)
