@file:OptIn(kotlinx.serialization.ExperimentalSerializationApi::class)

package io.github.amichne.kast.cli.publicshell

import io.github.amichne.kast.protocol.contract.CompletenessGap
import io.github.amichne.kast.protocol.contract.ImpactBoundaryUnresolvedDocument
import io.github.amichne.kast.protocol.contract.ImpactFlowUnsupportedDocument
import io.github.amichne.kast.protocol.contract.ImpactPeerContinuationReasonDocument
import io.github.amichne.kast.protocol.contract.ImpactScopeExclusionDocument
import io.github.amichne.kast.protocol.contract.ImpactSemanticBasisDocument
import io.github.amichne.kast.protocol.contract.ImpactSitePlacementDocument
import io.github.amichne.kast.protocol.contract.ImpactSourceRangeDocument
import io.github.amichne.kast.protocol.contract.ImpactTransferKindDocument
import io.github.amichne.kast.protocol.wire.presentation.LiveReadCliEvidence
import kotlinx.serialization.EncodeDefault
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable

/**
 * A row of a value paths page: a value path, read only for its sites, edges and terminal, or a path whose detail Kast
 * deferred to the retained result. Any other row type is outside the impact contract and fails the decode.
 */
@Serializable
internal sealed interface ImpactPathRow {
    @Serializable @SerialName("VALUE_PATH") data class ValuePath(val path: ImpactPathView) : ImpactPathRow

    @Serializable @SerialName("DEFERRED_DETAIL") data object Deferred : ImpactPathRow
}

/**
 * One value path: the site that produces the value, each step it takes, where it stops, and the Host's line and column
 * for each site it names. A site without a position is outside the path contract and fails the decode.
 */
@Serializable
internal data class ImpactPathView(
    val producer: ImpactSiteView,
    val steps: List<ImpactStepView>,
    val terminal: ImpactPathTerminalView,
    val positions: List<ImpactPositionView>,
) {
    init {
        val placed = positions.map { it.key }.toSet()
        require(placed.size == positions.size && namedSites().all { it in placed }) {
            "A value path positions each site it names once"
        }
    }

    private fun namedSites(): List<ImpactSiteKey> =
        (listOf(producer) + steps.mapNotNull { it.target() } + listOfNotNull(terminal.site())).map { it.key } +
            listOfNotNull(terminal.expression())

    /** The position of [site], which [init] proves is present, with the site's own basis when the page states other. */
    fun position(site: ImpactSiteView): ImpactSitePosition = position(site.key, site.enclosing.basis)

    /** The position of the range [key] names, which [init] proves is present, on the basis of the site it is in. */
    fun position(key: ImpactSiteKey, basis: ImpactSiteBasisView): ImpactSitePosition =
        ImpactSitePosition(
            key.file,
            key.range.start.value,
            key.range.end.value,
            positions.first { it.key == key }.placement,
            basis.own(),
        )
}

/** The Host's placement of one site range, keyed by the site's file and range. */
@Serializable
internal data class ImpactPositionView(
    val file: String,
    val range: ImpactSourceRangeDocument,
    val placement: ImpactSitePlacementDocument,
) {
    val key: ImpactSiteKey
        get() = ImpactSiteKey(file, range)
}

/** A site's identity: its workspace file and UTF-16 range. */
internal data class ImpactSiteKey(val file: String, val range: ImpactSourceRangeDocument)

/** A value site, read only for its file, basis and range; its identity stays on the retained result. */
@Serializable
internal data class ImpactSiteView(val enclosing: ImpactEnclosingView, val range: ImpactSourceRangeDocument) {
    val key: ImpactSiteKey
        get() = ImpactSiteKey(enclosing.file, range)
}

/** The declaration that encloses a site, read only for its workspace file and basis, as the Host presents them. */
@Serializable internal data class ImpactEnclosingView(val file: String, val basis: ImpactSiteBasisView)

@Serializable internal data class ImpactTransferView(val target: ImpactSiteView)

@Serializable
internal data class ImpactCompilerTransferView(val target: ImpactSiteView, val kind: ImpactTransferKindDocument)

/** One step of a path, each kind of the contract, read for the site it reaches. A boundary step names no site. */
@Serializable
internal sealed interface ImpactStepView {
    @Serializable
    @SerialName("REVIEWED_LIBRARY")
    data class ReviewedLibrary(val transfer: ImpactTransferView) : ImpactStepView

    @Serializable @SerialName("COMPILER") data class Compiler(val transfer: ImpactCompilerTransferView) : ImpactStepView

    @Serializable
    @SerialName("MODELED_REPRESENTATION")
    data class ModeledRepresentation(val application: ImpactTransferView) : ImpactStepView

    @Serializable @SerialName("MODELED_BOUNDARY") data object ModeledBoundary : ImpactStepView
}

/** Where a path stops: each terminal of the path contract, with its closed reason and the site it names, if any. */
@Serializable
internal sealed interface ImpactPathTerminalView {
    @Serializable
    @SerialName("UNRESOLVED_PEER_CONTINUATION")
    data class UnresolvedPeerContinuation(
        val target: ImpactSiteView,
        val reason: ImpactPeerContinuationReasonDocument,
    ) : ImpactPathTerminalView

    @Serializable @SerialName("CONSUMER") data class Consumer(val site: ImpactSiteView) : ImpactPathTerminalView

    @Serializable @SerialName("MODELED_TERMINAL") data object ModeledTerminal : ImpactPathTerminalView

    @Serializable
    @SerialName("UNRESOLVED_FLOW")
    data class UnresolvedFlow(
        val site: ImpactSiteView,
        val cause: ImpactFlowUnsupportedDocument,
        val evidence: ImpactStopEvidenceView,
    ) : ImpactPathTerminalView

    @Serializable @SerialName("EXECUTION_STOP") data object ExecutionStop : ImpactPathTerminalView

    @Serializable @SerialName("UNRESOLVED_READ") data object UnresolvedRead : ImpactPathTerminalView

    @Serializable
    @SerialName("UNRESOLVED_BOUNDARY")
    data class UnresolvedBoundary(val reason: ImpactBoundaryUnresolvedDocument) : ImpactPathTerminalView

    @Serializable @SerialName("SUPPORTED_DOMAIN_END") data object SupportedDomainEnd : ImpactPathTerminalView

    @Serializable
    @SerialName("EXPLICIT_SCOPE_EXCLUSION")
    data class ExplicitScopeExclusion(val site: ImpactSiteView, val cause: ImpactScopeExclusionDocument) :
        ImpactPathTerminalView
}

/**
 * The evidence of an unresolved flow, read only for the expression where the flow stops. Evidence that names no
 * expression reads as [Unnamed].
 */
@Serializable
internal sealed interface ImpactStopEvidenceView {
    @Serializable @SerialName("NONE") data object None : ImpactStopEvidenceView

    @Serializable
    @SerialName("STRING_CONVERSION")
    data class StringConversion(@SerialName("entry_range") val entryRange: ImpactSourceRangeDocument) :
        ImpactStopEvidenceView

    @Serializable @SerialName("CALLBACK_INPUT") data object CallbackInput : ImpactStopEvidenceView

    @Serializable
    @SerialName("EXPRESSION")
    data class Expression(val range: ImpactSourceRangeDocument) : ImpactStopEvidenceView

    @Serializable @SerialName("IMPLEMENTATION_DISPATCH") data object ImplementationDispatch : ImpactStopEvidenceView
}

/** The range of the expression where the flow stops, when the evidence names one. */
private fun ImpactStopEvidenceView.range(): ImpactSourceRangeDocument? =
    when (this) {
        ImpactStopEvidenceView.None -> null
        is ImpactStopEvidenceView.StringConversion -> entryRange
        ImpactStopEvidenceView.CallbackInput -> null
        is ImpactStopEvidenceView.Expression -> range
        ImpactStopEvidenceView.ImplementationDispatch -> null
    }

/** The path as the report prints it: its producer, each step with its edge, and its stop. */
internal fun ImpactPathView.report(): ImpactPathReport =
    ImpactPathReport(
        from = position(producer),
        steps = steps.map { step -> ImpactPathStep(step.edge(), step.target()?.let(::position)) },
        stop =
            ImpactPathStop(
                terminal.frontier(),
                terminal.site()?.let(::position),
                terminal.site()?.let { site -> terminal.expression()?.let { position(it, site.enclosing.basis) } },
            ),
    )

private fun ImpactStepView.edge(): String =
    when (this) {
        is ImpactStepView.Compiler ->
            ImpactTransferKindDocument.serializer().descriptor.getElementName(transfer.kind.ordinal)
        is ImpactStepView.ReviewedLibrary -> ImpactStepView.ReviewedLibrary.serializer().descriptor.serialName
        is ImpactStepView.ModeledRepresentation ->
            ImpactStepView.ModeledRepresentation.serializer().descriptor.serialName
        ImpactStepView.ModeledBoundary -> ImpactStepView.ModeledBoundary.serializer().descriptor.serialName
    }

/** The site a step reaches; a boundary step names none. */
private fun ImpactStepView.target(): ImpactSiteView? =
    when (this) {
        is ImpactStepView.Compiler -> transfer.target
        is ImpactStepView.ReviewedLibrary -> transfer.target
        is ImpactStepView.ModeledRepresentation -> application.target
        ImpactStepView.ModeledBoundary -> null
    }

/** The same frontier names as a finding's terminal, so a path and the findings count one stop the same way. */
private fun ImpactPathTerminalView.frontier(): String =
    when (this) {
        is ImpactPathTerminalView.UnresolvedPeerContinuation ->
            ImpactTerminalDocument.UnresolvedPeerContinuation(reason).frontier()
        is ImpactPathTerminalView.Consumer -> ImpactTerminalDocument.Consumer.frontier()
        ImpactPathTerminalView.ModeledTerminal -> ImpactTerminalDocument.ModeledTerminal.frontier()
        is ImpactPathTerminalView.UnresolvedFlow -> ImpactTerminalDocument.UnresolvedFlow(cause).frontier()
        ImpactPathTerminalView.ExecutionStop -> ImpactTerminalDocument.ExecutionStop.frontier()
        ImpactPathTerminalView.UnresolvedRead -> ImpactTerminalDocument.UnresolvedRead.frontier()
        is ImpactPathTerminalView.UnresolvedBoundary -> ImpactTerminalDocument.UnresolvedBoundary(reason).frontier()
        ImpactPathTerminalView.SupportedDomainEnd -> ImpactTerminalDocument.SupportedDomainEnd.frontier()
        is ImpactPathTerminalView.ExplicitScopeExclusion ->
            ImpactTerminalDocument.ExplicitScopeExclusion(cause).frontier()
    }

/** The expression where an unresolved flow stops, in the file of its site, when its evidence names one. */
private fun ImpactPathTerminalView.expression(): ImpactSiteKey? =
    when (this) {
        is ImpactPathTerminalView.UnresolvedFlow -> evidence.range()?.let { ImpactSiteKey(site.enclosing.file, it) }
        is ImpactPathTerminalView.UnresolvedPeerContinuation,
        is ImpactPathTerminalView.Consumer,
        ImpactPathTerminalView.ModeledTerminal,
        ImpactPathTerminalView.ExecutionStop,
        ImpactPathTerminalView.UnresolvedRead,
        is ImpactPathTerminalView.UnresolvedBoundary,
        ImpactPathTerminalView.SupportedDomainEnd,
        is ImpactPathTerminalView.ExplicitScopeExclusion -> null
    }

/** The site where a path stops, for the terminals that the view reads with one. */
private fun ImpactPathTerminalView.site(): ImpactSiteView? =
    when (this) {
        is ImpactPathTerminalView.UnresolvedPeerContinuation -> target
        is ImpactPathTerminalView.Consumer -> site
        ImpactPathTerminalView.ModeledTerminal -> null
        is ImpactPathTerminalView.UnresolvedFlow -> site
        ImpactPathTerminalView.ExecutionStop -> null
        ImpactPathTerminalView.UnresolvedRead -> null
        is ImpactPathTerminalView.UnresolvedBoundary -> null
        ImpactPathTerminalView.SupportedDomainEnd -> null
        is ImpactPathTerminalView.ExplicitScopeExclusion -> site
    }

/**
 * A source place as the Host names it: a workspace file and a UTF-16 range, which is the site's identity, and the
 * Host's line and column for that range, or the reason it placed none. The report computes no line itself.
 */
@Serializable
internal data class ImpactSitePosition(
    val file: String,
    val start: Int,
    val end: Int,
    val placement: ImpactSitePlacementDocument,
    /** The site's own basis, only when it differs from the live basis that the report states once. */
    @EncodeDefault(EncodeDefault.Mode.NEVER) val basis: ImpactSemanticBasisDocument? = null,
)

/** One step of a path: the transfer kind or step kind of its edge, and the site it reaches, when it names one. */
@Serializable
internal data class ImpactPathStep(
    val edge: String,
    @EncodeDefault(EncodeDefault.Mode.NEVER) val to: ImpactSitePosition? = null,
)

/**
 * Where a path stops: its frontier, as the findings name it, the site of the terminal, when it names one, and the
 * expression where an unresolved flow stops, when its evidence names one.
 */
@Serializable
internal data class ImpactPathStop(
    val frontier: String,
    @EncodeDefault(EncodeDefault.Mode.NEVER) val at: ImpactSitePosition? = null,
    @EncodeDefault(EncodeDefault.Mode.NEVER) val expression: ImpactSitePosition? = null,
)

@Serializable
internal data class ImpactPathReport(
    val from: ImpactSitePosition,
    val steps: List<ImpactPathStep>,
    val stop: ImpactPathStop,
)

/** At most this many value paths are printed in a report; the rest are counted and stay on the retained result. */
internal const val IMPACT_PATHS_SHOWN = 32

/**
 * The value paths of one page that a report prints, the number of its paths that it does not, and the live basis that
 * the page states once for its sites.
 */
internal data class ImpactPathsShown(
    val paths: List<ImpactPathReport>,
    val left: Int,
    val live: LiveReadCliEvidence?,
    /** What keeps the page from proving every path: its coverage, and a rejected completion that it names. */
    val gaps: List<CompletenessGap>,
) {
    companion object {
        /** Null when a printed site refers to a stated basis that the page does not state. */
        fun of(page: SitesPageDocument<ImpactPathRow>): ImpactPathsShown? {
            val shown =
                page.items.filterIsInstance<ImpactPathRow.ValuePath>().take(IMPACT_PATHS_SHOWN).map { it.path.report() }
            if (page.live == null && shown.any { path -> path.sites().any { it.basis == null } }) return null
            val gaps = buildList {
                if (!page.coverage.exhaustive) add(CompletenessGap.NOT_EXHAUSTIVE)
                when (page.interpretation) {
                    is SitesInterpretationDocument.EvidenceOnly -> add(CompletenessGap.PARTIAL_REPLY)
                    SitesInterpretationDocument.QueryResult,
                    SitesInterpretationDocument.SourceRelationships -> Unit
                }
            }
            return ImpactPathsShown(
                shown,
                (page.rowWindow?.total?.value ?: page.items.size) - shown.size,
                page.live,
                gaps,
            )
        }
    }
}

/** Every site that the report prints for one path. */
private fun ImpactPathReport.sites(): List<ImpactSitePosition> =
    listOf(from) + steps.mapNotNull { it.to } + listOfNotNull(stop.at, stop.expression)
