@file:OptIn(kotlinx.serialization.ExperimentalSerializationApi::class)

package io.github.amichne.kast.cli.publicshell

import io.github.amichne.kast.protocol.contract.ImpactBoundaryUnresolvedDocument
import io.github.amichne.kast.protocol.contract.ImpactFlowUnsupportedDocument
import io.github.amichne.kast.protocol.contract.ImpactPeerContinuationReasonDocument
import io.github.amichne.kast.protocol.contract.ImpactScopeExclusionDocument
import io.github.amichne.kast.protocol.contract.QueryImpactProducerDocument
import io.github.amichne.kast.protocol.contract.QueryOccurrenceProducerDocument
import io.github.amichne.kast.protocol.contract.QueryProducerSeedUnavailableDocument
import io.github.amichne.kast.protocol.wire.presentation.LiveReadCliEvidence
import kotlinx.serialization.EncodeDefault
import kotlinx.serialization.ExperimentalSerializationApi
import kotlinx.serialization.KSerializer
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.descriptors.SerialDescriptor

/** A row of a callers occurrences page. Any other row type is outside the impact contract and fails the decode. */
@Serializable
internal sealed interface ImpactCallerRow {
    /** The wire carries at most one of the two fields; [producer] refines them into one contract case. */
    @Serializable
    @SerialName("OCCURRENCE")
    data class Occurrence(
        @SerialName("producer_seed") val producerSeed: QueryImpactProducerDocument? = null,
        @SerialName("producer_seed_unavailable")
        val producerSeedUnavailable: QueryProducerSeedUnavailableDocument? = null,
    ) : ImpactCallerRow
}

/** A row of a findings page: one finding of the retained investigation, read only for its terminal. */
@Serializable
internal sealed interface ImpactFindingRow {
    val terminal: ImpactTerminalDocument

    @Serializable
    @SerialName("IMPACT_WITNESS")
    data class Witness(val item: ImpactFindingItemDocument) : ImpactFindingRow {
        override val terminal: ImpactTerminalDocument
            get() = item.witness.finding.terminal
    }
}

@Serializable internal data class ImpactFindingItemDocument(val witness: ImpactFindingWitnessDocument)

/** The findings section holds findings only; any other witness fails the decode. */
@Serializable
internal sealed interface ImpactFindingWitnessDocument {
    val finding: ImpactFindingTerminalHolder

    @Serializable
    @SerialName("FINDING")
    data class Finding(override val finding: ImpactFindingTerminalHolder) : ImpactFindingWitnessDocument
}

@Serializable internal data class ImpactFindingTerminalHolder(val terminal: ImpactTerminalDocument)

/**
 * Where one finding's path stops: each terminal of the contract, with the closed reason it names, if any. The other
 * fields of a terminal stay on the retained result.
 */
@Serializable
internal sealed interface ImpactTerminalDocument {
    @Serializable
    @SerialName("UNRESOLVED_PEER_CONTINUATION")
    data class UnresolvedPeerContinuation(val reason: ImpactPeerContinuationReasonDocument) : ImpactTerminalDocument

    @Serializable @SerialName("CONSUMER") data object Consumer : ImpactTerminalDocument

    @Serializable @SerialName("MODELED_TERMINAL") data object ModeledTerminal : ImpactTerminalDocument

    @Serializable
    @SerialName("UNRESOLVED_FLOW")
    data class UnresolvedFlow(val cause: ImpactFlowUnsupportedDocument) : ImpactTerminalDocument

    @Serializable @SerialName("UNRESOLVED_READ") data object UnresolvedRead : ImpactTerminalDocument

    @Serializable
    @SerialName("UNRESOLVED_BOUNDARY")
    data class UnresolvedBoundary(val reason: ImpactBoundaryUnresolvedDocument) : ImpactTerminalDocument

    @Serializable @SerialName("EXECUTION_STOP") data object ExecutionStop : ImpactTerminalDocument

    @Serializable @SerialName("SUPPORTED_DOMAIN_END") data object SupportedDomainEnd : ImpactTerminalDocument

    @Serializable
    @SerialName("EXPLICIT_SCOPE_EXCLUSION")
    data class ExplicitScopeExclusion(val cause: ImpactScopeExclusionDocument) : ImpactTerminalDocument
}

/** The terminal's wire name, then `:` and its reason's wire name when it names one. */
internal fun ImpactTerminalDocument.frontier(): String =
    when (this) {
        is ImpactTerminalDocument.UnresolvedPeerContinuation ->
            named(
                ImpactTerminalDocument.UnresolvedPeerContinuation.serializer().descriptor,
                ImpactPeerContinuationReasonDocument.serializer(),
                reason,
            )
        ImpactTerminalDocument.Consumer -> ImpactTerminalDocument.Consumer.serializer().descriptor.serialName
        ImpactTerminalDocument.ModeledTerminal ->
            ImpactTerminalDocument.ModeledTerminal.serializer().descriptor.serialName
        is ImpactTerminalDocument.UnresolvedFlow ->
            named(
                ImpactTerminalDocument.UnresolvedFlow.serializer().descriptor,
                ImpactFlowUnsupportedDocument.serializer(),
                cause,
            )
        ImpactTerminalDocument.UnresolvedRead ->
            ImpactTerminalDocument.UnresolvedRead.serializer().descriptor.serialName
        is ImpactTerminalDocument.UnresolvedBoundary ->
            named(
                ImpactTerminalDocument.UnresolvedBoundary.serializer().descriptor,
                ImpactBoundaryUnresolvedDocument.serializer(),
                reason,
            )
        ImpactTerminalDocument.ExecutionStop -> ImpactTerminalDocument.ExecutionStop.serializer().descriptor.serialName
        ImpactTerminalDocument.SupportedDomainEnd ->
            ImpactTerminalDocument.SupportedDomainEnd.serializer().descriptor.serialName
        is ImpactTerminalDocument.ExplicitScopeExclusion ->
            named(
                ImpactTerminalDocument.ExplicitScopeExclusion.serializer().descriptor,
                ImpactScopeExclusionDocument.serializer(),
                cause,
            )
    }

private fun <E : Enum<E>> named(terminal: SerialDescriptor, reasons: KSerializer<E>, reason: E): String =
    terminal.serialName + ":" + reasons.descriptor.getElementName(reason.ordinal)

/** The report of a proven run, in the field order the recipe shell printed. */
@Serializable
internal data class ImpactTracedReport(
    /** Complete: the run proved every value path. */
    @EncodeDefault(EncodeDefault.Mode.ALWAYS) val completeness: ReportCompleteness = ReportCompleteness.COMPLETE,
    /** Every value path of the run, on every page. */
    val paths: Int,
    /** An issued retained-result reference, copied unchanged. */
    val result: String,
    /** The live basis of the printed paths, stated once; a site on another basis prints its own. */
    @EncodeDefault(EncodeDefault.Mode.NEVER) val live: LiveReadCliEvidence? = null,
    @SerialName("seed_listing") val seedListing: ImpactSeedListing,
    /** At most [IMPACT_PATHS_SHOWN] paths of the first page, in the order Kast lists them. */
    @SerialName("value_paths") val valuePaths: List<ImpactPathReport>,
    /** The paths of the run that [valuePaths] does not print; read them from [result]. */
    @SerialName("value_paths_left") val valuePathsLeft: Int,
) {
    init {
        require(completeness.state == CompletenessState.COMPLETE) { "A traced run is complete" }
    }
}

/** The report of a run that is not proven complete: where its retained paths stop. */
@Serializable
internal data class ImpactQualifiedReport(
    /** Partial, with the gap that keeps the run from being proven complete. */
    val completeness: ReportCompleteness,
    /** An issued retained-result reference, copied unchanged. */
    val result: String,
    /** The live basis of the printed paths, stated once; a site on another basis prints its own. */
    @EncodeDefault(EncodeDefault.Mode.NEVER) val live: LiveReadCliEvidence? = null,
    val frontiers: List<ImpactFrontierCount>,
    @SerialName("seed_listing") val seedListing: ImpactSeedListing,
    /** At most [IMPACT_PATHS_SHOWN] proven paths of the first retained page, in the order Kast lists them. */
    @SerialName("value_paths") val valuePaths: List<ImpactPathReport>,
    /** The paths on that page that [valuePaths] does not print; read every path from [result]. */
    @SerialName("value_paths_left") val valuePathsLeft: Int,
) {
    init {
        require(completeness.state == CompletenessState.PARTIAL) { "A qualified run is partial" }
    }
}

@Serializable internal data class ImpactFrontierCount(val frontier: String, val count: Int)

/** No callers row at the selected position carries a seed: why each other call has none, and how to choose again. */
@Serializable
internal data class ImpactSeedRefusal(
    /** First, as the recipe shell reads a refusal from its opening characters. */
    @EncodeDefault(EncodeDefault.Mode.ALWAYS) val type: SitesRefusalType = SitesRefusalType.RECIPE_REJECTED,
    @EncodeDefault(EncodeDefault.Mode.ALWAYS)
    @kotlinx.serialization.SerialName("failure")
    val reason: ImpactSeedRefusalReason = ImpactSeedRefusalReason.PRODUCER_SEED_UNAVAILABLE,
    val causes: List<ImpactSeedCause>,
    /** The number of proven callers rows that carry a seed. */
    val seeds: Int,
    @SerialName("seed_listing") val seedListing: ImpactSeedListing,
) {
    @EncodeDefault(EncodeDefault.Mode.ALWAYS) val recovery: String = seedRecovery(causes, seeds)

    companion object {
        fun of(producers: List<QueryOccurrenceProducerDocument>, seeds: Int, listing: ImpactSeedListing) =
            ImpactSeedRefusal(causes = unavailableCauses(producers), seeds = seeds, seedListing = listing)
    }
}

/**
 * The callers listing that `--seed` numbers. A seed is a call expression, so its value flow does not depend on this
 * listing; only the choice of seeds does. A partial listing proves its rows only, and [instruction] says so.
 */
@OptIn(ExperimentalSerializationApi::class)
@ConsistentCopyVisibility
@Serializable
internal data class ImpactSeedListing
private constructor(
    val completeness: ReportCompleteness,
    @EncodeDefault(EncodeDefault.Mode.NEVER) val instruction: String? = null,
) {
    companion object {
        /** Kast proved every callers row in the requested scope. */
        val COMPLETE = ImpactSeedListing(ReportCompleteness.COMPLETE)

        /** Kast proved the listed rows only; the gaps of [completeness] say why the rest is open. */
        fun of(completeness: ReportCompleteness): ImpactSeedListing {
            require(!completeness.proven()) { "A partial seed listing names a gap" }
            return ImpactSeedListing(completeness, SEED_LISTING_INSTRUCTION)
        }
    }
}

private const val SEED_LISTING_INSTRUCTION =
    "Kast did not prove the callers listing complete: other calls to the declaration can exist, and --seed " +
        "numbers only the seeds this listing proves. The value flow from the selected seed does not depend " +
        "on that listing."

private fun seedRecovery(causes: List<ImpactSeedCause>, seeds: Int): String {
    val reasons =
        if (causes.isEmpty()) "No callers row invokes it as a call that produces a value."
        else
            "Callers rows invoke it without a seed: " +
                causes.joinToString(", ") { "${it.cause.name} ${it.count}" } +
                ". CONVENTION_CALL is operator or convention syntax, JAVA_CALL_SITE a call in Java source, " +
                "CONSTRUCTOR_UNAVAILABLE a constructor without source, INLINED_CALLABLE_REFERENCE a callable " +
                "reference that an inline call runs. Seed from a Kotlin call expression that invokes it."
    return if (seeds == 0) reasons else "$reasons Only $seeds callers rows carry a seed; choose --seed 1 to $seeds."
}

@Serializable
internal enum class ImpactSeedRefusalReason(val exit: PublicShellExit) {
    /** The selection names no seeded call: it is an input that Kast cannot trace. */
    PRODUCER_SEED_UNAVAILABLE(PublicShellExit.INPUT)
}

@Serializable internal data class ImpactSeedCause(val cause: QueryProducerSeedUnavailableDocument, val count: Int)

@Serializable
internal data class ImpactRefusal(
    /** First, as the recipe shell reads a refusal from its opening characters. */
    @EncodeDefault(EncodeDefault.Mode.ALWAYS) val type: SitesRefusalType = SitesRefusalType.RECIPE_REJECTED,
    @kotlinx.serialization.SerialName("failure") val reason: ImpactRefusalReason,
)

/** Each reason the impact command states no report, other than a page refusal, with its exit status. */
@Serializable
internal enum class ImpactRefusalReason(val exit: PublicShellExit) {
    /** A callers row names both a seed and a reason for none. */
    SEED_CONTRADICTED(PublicShellExit.PROTOCOL),
    /** A complete run retained no result, though the command asked for one. */
    RESULT_NOT_RETAINED(PublicShellExit.PROTOCOL),
}
