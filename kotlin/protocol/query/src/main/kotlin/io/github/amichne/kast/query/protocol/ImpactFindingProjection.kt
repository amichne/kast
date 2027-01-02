package io.github.amichne.kast.query.protocol

import io.github.amichne.kast.kernel.Refinement
import io.github.amichne.kast.protocol.contract.BoundedProtocolList
import io.github.amichne.kast.protocol.contract.ImpactFindingBranchDocument
import io.github.amichne.kast.protocol.contract.ImpactFindingDocument
import io.github.amichne.kast.protocol.contract.ImpactFindingEvidenceReferenceDocument
import io.github.amichne.kast.protocol.contract.ImpactFindingLastEdgeDocument
import io.github.amichne.kast.protocol.contract.ImpactFindingProvenanceDocument
import io.github.amichne.kast.protocol.contract.ImpactFindingRepresentationDocument
import io.github.amichne.kast.protocol.contract.ImpactRequiredObligationDocument
import io.github.amichne.kast.protocol.contract.ImpactSiteKeyDocument
import io.github.amichne.kast.protocol.contract.ImpactSitePositionDocument
import io.github.amichne.kast.protocol.contract.QueryDiscoveryCountDocument
import io.github.amichne.kast.protocol.contract.QueryResultRowReference
import io.github.amichne.kast.query.contract.QueryImpactFinding
import io.github.amichne.kast.query.contract.QueryImpactPath
import io.github.amichne.kast.query.contract.QueryImpactPlacementKey
import io.github.amichne.kast.query.contract.QueryImpactPlacements
import io.github.amichne.kast.query.contract.QueryImpactRepresentation
import io.github.amichne.kast.query.contract.QueryImpactStep
import io.github.amichne.kast.query.contract.QueryImpactTerminal
import io.github.amichne.kast.query.contract.requiredObligations
import io.github.amichne.kast.query.contract.stopExpression
import io.github.amichne.kast.relation.contract.BoundaryObligation
import io.github.amichne.kast.relation.contract.RepresentationHistory
import io.github.amichne.kast.relation.contract.RepresentationModelApplication
import io.github.amichne.kast.relation.contract.ValueSite

/**
 * The admitted original path link expands every omitted compiler step and full model payload. The finding also names
 * the last edge that its path confirms, the obligations that the path leaves open, and the Host's position and excerpt
 * of each place it names.
 */
internal fun QueryImpactFinding.findingDocument(
    rowId: QueryResultRowReference,
    placements: QueryImpactPlacements,
): ImpactProjected<ImpactFindingDocument> =
    path
        .lastEdgeDocument()
        .impactZip(path.requiredObligations().impactRequirements())
        .impactZip(path.findingRanges().positionsDocument(placements))
        .impactThen { (stop, positions) ->
            val (lastEdge, missing) = stop
            summaryDocument(rowId, lastEdge, missing, positions)
        }

private fun QueryImpactFinding.summaryDocument(
    rowId: QueryResultRowReference,
    lastEdge: ImpactFindingLastEdgeDocument,
    missing: BoundedProtocolList<ImpactRequiredObligationDocument>,
    positions: BoundedProtocolList<ImpactSitePositionDocument>,
): ImpactProjected<ImpactFindingDocument> =
    QueryDiscoveryCountDocument.parse(pathOrdinal.value.toLong())
        .impactFailure(ImpactPathProjectionFailure::Count)
        .impactZip(path.producer.impactDocument())
        .impactZip(path.destination.impactDocument())
        .impactZip(path.representation.findingDocument())
        .impactZip(path.terminal.findingDocument())
        .impactZip(path.boundaryObligations().impactEach { it.impactDocument() })
        .impactZip(
            path.steps
                .filterIsInstance<QueryImpactStep.ReviewedLibrary>()
                .map { it.transfer }
                .distinctBy { it.binding to it.relation }
                .impactEach { it.relationshipDocument() }
        )
        .impactZip(path.classificationDocument())
        .impactMap { (values, classification) ->
            val (fields, reviewed) = values
            val (finding, obligations) = fields
            ImpactFindingDocument(
                ImpactFindingEvidenceReferenceDocument(finding.first.first.first.first, rowId),
                finding.first.first.first.second,
                finding.first.first.second,
                finding.first.second,
                finding.second,
                obligations,
                classification,
                lastEdge,
                missing,
                positions,
                reviewed,
            )
        }

/** The producer, both ends of the last edge, the destination and the stop expression, each once. */
private fun QueryImpactPath.findingRanges(): List<QueryImpactPlacementKey> =
    (listOf(producer) + listOfNotNull(steps.lastOrNull()).flatMap { listOf(it.source, it.target) } + destination).map(
        QueryImpactPlacementKey::of
    ) + listOfNotNull(stopExpression()?.key)

private fun QueryImpactPath.lastEdgeDocument(): ImpactProjected<ImpactFindingLastEdgeDocument> =
    when (val step = steps.lastOrNull()) {
        null -> Refinement.Refined(ImpactFindingLastEdgeDocument.None)
        is QueryImpactStep ->
            step.source.keyDocument().impactZip(step.target.keyDocument()).impactMap { (from, to) ->
                when (step) {
                    is QueryImpactStep.Compiler ->
                        ImpactFindingLastEdgeDocument.Compiler(step.transfer.kind.impactDocument(), from, to)
                    is QueryImpactStep.ReviewedLibrary -> ImpactFindingLastEdgeDocument.ReviewedLibrary(from, to)
                    is QueryImpactStep.ModeledRepresentation ->
                        ImpactFindingLastEdgeDocument.ModeledRepresentation(from, to)
                    is QueryImpactStep.ModeledBoundary -> ImpactFindingLastEdgeDocument.ModeledBoundary(from, to)
                }
            }
    }

private fun ValueSite.keyDocument(): ImpactProjected<ImpactSiteKeyDocument> =
    enclosing.file.stableValue.impactText().impactZip(range.impactDocument()).impactMap { (file, range) ->
        ImpactSiteKeyDocument(file, range)
    }

internal fun QueryImpactRepresentation.findingDocument(): ImpactProjected<ImpactFindingRepresentationDocument> =
    when (this) {
        QueryImpactRepresentation.NotModeled -> Refinement.Refined(ImpactFindingRepresentationDocument.NotModeled)
        is QueryImpactRepresentation.Present ->
            evidence.branches
                .impactEach { branch ->
                    branch.current
                        .impactDocument()
                        .impactZip(
                            branch.history
                                .filterNot { it is RepresentationHistory.CompilerTransfer }
                                .impactEach { it.findingDocument() }
                        )
                        .impactMap { (current, provenance) -> ImpactFindingBranchDocument(current, provenance) }
                }
                .impactMap(ImpactFindingRepresentationDocument::Present)
    }

private fun RepresentationHistory.findingDocument(): ImpactProjected<ImpactFindingProvenanceDocument> =
    when (this) {
        is RepresentationHistory.ReviewedTransfer ->
            transfer.relationshipDocument().impactMap(ImpactFindingProvenanceDocument::ReviewedLibrary)
        is RepresentationHistory.Origin ->
            reference.impactDocument().impactZip(rule.state.impactDocument()).impactMap { (reference, state) ->
                ImpactFindingProvenanceDocument.Origin(reference, state)
            }
        is RepresentationModelApplication.Transfer ->
            reference.impactDocument().impactMap(ImpactFindingProvenanceDocument::ModeledTransfer)
        is RepresentationModelApplication.Transformation ->
            reference.impactDocument().impactMap(ImpactFindingProvenanceDocument::ModeledTransformation)
        is RepresentationHistory.BoundaryModel ->
            reference.impactDocument().impactMap(ImpactFindingProvenanceDocument::BoundaryModel)
        is RepresentationHistory.Unmodeled -> Refinement.Refined(ImpactFindingProvenanceDocument.Unmodeled)
        is RepresentationHistory.CompilerTransfer ->
            Refinement.Rejected(ImpactPathProjectionFailure.DOMAIN_PROJECTION_REJECTED)
    }

private fun QueryImpactPath.boundaryObligations(): List<BoundaryObligation> =
    steps.flatMap { step ->
        when (step) {
            is QueryImpactStep.ModeledBoundary -> step.connection.obligations
            is QueryImpactStep.Compiler,
            is QueryImpactStep.ReviewedLibrary,
            is QueryImpactStep.ModeledRepresentation -> emptyList()
        }
    } +
        when (val terminal = terminal) {
            is QueryImpactTerminal.ModeledTerminal -> terminal.boundary.obligations
            is QueryImpactTerminal.Unresolved.Boundary -> listOf(terminal.boundary.obligation)
            is QueryImpactTerminal.Unresolved.PeerContinuation,
            is QueryImpactTerminal.Consumer,
            is QueryImpactTerminal.Unresolved.Flow,
            is QueryImpactTerminal.Unresolved.ExecutionStop,
            is QueryImpactTerminal.Unresolved.ReadRejected,
            is QueryImpactTerminal.SupportedDomainEnd,
            is QueryImpactTerminal.ExplicitScopeExclusion -> emptyList()
        }
