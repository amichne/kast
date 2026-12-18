@file:OptIn(kotlinx.serialization.ExperimentalSerializationApi::class)

package io.github.amichne.kast.cli.publicshell

import io.github.amichne.kast.protocol.contract.ImpactBoundaryUnresolvedDocument
import io.github.amichne.kast.protocol.contract.ImpactFlowUnsupportedDocument
import io.github.amichne.kast.protocol.contract.ImpactPeerContinuationReasonDocument
import io.github.amichne.kast.protocol.contract.ImpactScopeExclusionDocument
import io.github.amichne.kast.protocol.contract.ImpactSourceRangeDocument
import io.github.amichne.kast.protocol.contract.ImpactTransferKindDocument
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

/** One value path: the site that produces the value, each step it takes, and where it stops. */
@Serializable
internal data class ImpactPathView(
    val producer: ImpactSiteView,
    val steps: List<ImpactStepView>,
    val terminal: ImpactPathTerminalView,
)

/** A value site, read only for where the Host places it; its identity stays on the retained result. */
@Serializable
internal data class ImpactSiteView(val enclosing: ImpactEnclosingView, val range: ImpactSourceRangeDocument) {
    fun position(): ImpactSitePosition = ImpactSitePosition(enclosing.file, range.start.value, range.end.value)
}

/** The declaration that encloses a site, read only for its workspace file, as the Host presents it. */
@Serializable internal data class ImpactEnclosingView(val file: String)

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
    data class UnresolvedFlow(val site: ImpactSiteView, val cause: ImpactFlowUnsupportedDocument) :
        ImpactPathTerminalView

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

/** The path as the report prints it: its producer, each step with its edge, and its stop. */
internal fun ImpactPathView.report(): ImpactPathReport =
    ImpactPathReport(from = producer.position(), steps = steps.map { it.report() }, stop = terminal.stop())

private fun ImpactStepView.report(): ImpactPathStep =
    when (this) {
        is ImpactStepView.Compiler ->
            ImpactPathStep(
                ImpactTransferKindDocument.serializer().descriptor.getElementName(transfer.kind.ordinal),
                transfer.target.position(),
            )
        is ImpactStepView.ReviewedLibrary ->
            ImpactPathStep(
                ImpactStepView.ReviewedLibrary.serializer().descriptor.serialName,
                transfer.target.position(),
            )
        is ImpactStepView.ModeledRepresentation ->
            ImpactPathStep(
                ImpactStepView.ModeledRepresentation.serializer().descriptor.serialName,
                application.target.position(),
            )
        ImpactStepView.ModeledBoundary ->
            ImpactPathStep(ImpactStepView.ModeledBoundary.serializer().descriptor.serialName, null)
    }

/** The same frontier names as a finding's terminal, so a path and the findings count one stop the same way. */
private fun ImpactPathTerminalView.stop(): ImpactPathStop =
    when (this) {
        is ImpactPathTerminalView.UnresolvedPeerContinuation ->
            ImpactPathStop(ImpactTerminalDocument.UnresolvedPeerContinuation(reason).frontier(), target.position())
        is ImpactPathTerminalView.Consumer ->
            ImpactPathStop(ImpactTerminalDocument.Consumer.frontier(), site.position())
        ImpactPathTerminalView.ModeledTerminal ->
            ImpactPathStop(ImpactTerminalDocument.ModeledTerminal.frontier(), null)
        is ImpactPathTerminalView.UnresolvedFlow ->
            ImpactPathStop(ImpactTerminalDocument.UnresolvedFlow(cause).frontier(), site.position())
        ImpactPathTerminalView.ExecutionStop -> ImpactPathStop(ImpactTerminalDocument.ExecutionStop.frontier(), null)
        ImpactPathTerminalView.UnresolvedRead -> ImpactPathStop(ImpactTerminalDocument.UnresolvedRead.frontier(), null)
        is ImpactPathTerminalView.UnresolvedBoundary ->
            ImpactPathStop(ImpactTerminalDocument.UnresolvedBoundary(reason).frontier(), null)
        ImpactPathTerminalView.SupportedDomainEnd ->
            ImpactPathStop(ImpactTerminalDocument.SupportedDomainEnd.frontier(), null)
        is ImpactPathTerminalView.ExplicitScopeExclusion ->
            ImpactPathStop(ImpactTerminalDocument.ExplicitScopeExclusion(cause).frontier(), site.position())
    }

/**
 * A source place as the Host names it: a workspace file and a UTF-16 range, which is the site's identity. The Host
 * issues no line or column for a value site yet, so the report does not compute one from the offsets.
 */
@Serializable internal data class ImpactSitePosition(val file: String, val start: Int, val end: Int)

/** One step of a path: the transfer kind or step kind of its edge, and the site it reaches, when it names one. */
@Serializable
internal data class ImpactPathStep(
    val edge: String,
    @EncodeDefault(EncodeDefault.Mode.NEVER) val to: ImpactSitePosition? = null,
)

/** Where a path stops: its frontier, as the findings name it, and the site of the terminal, when it names one. */
@Serializable
internal data class ImpactPathStop(
    val frontier: String,
    @EncodeDefault(EncodeDefault.Mode.NEVER) val at: ImpactSitePosition? = null,
)

@Serializable
internal data class ImpactPathReport(
    val from: ImpactSitePosition,
    val steps: List<ImpactPathStep>,
    val stop: ImpactPathStop,
)

/** At most this many value paths are printed in a report; the rest are counted and stay on the retained result. */
internal const val IMPACT_PATHS_SHOWN = 32

/** The value paths of one page that a report prints, and the number of its paths that it does not. */
internal data class ImpactPathsShown(val paths: List<ImpactPathReport>, val left: Int) {
    companion object {
        fun of(page: SitesPageDocument<ImpactPathRow>): ImpactPathsShown {
            val shown =
                page.items.filterIsInstance<ImpactPathRow.ValuePath>().take(IMPACT_PATHS_SHOWN).map { it.path.report() }
            return ImpactPathsShown(shown, (page.rowWindow?.total?.value ?: page.items.size) - shown.size)
        }
    }
}
