package io.github.amichne.kast.query.protocol

import io.github.amichne.kast.kernel.Refinement
import io.github.amichne.kast.protocol.contract.ImpactNativeObservationTerminalDocument
import io.github.amichne.kast.protocol.contract.ImpactNativeReadReceiptDocument
import io.github.amichne.kast.protocol.contract.ImpactWitnessDocument
import io.github.amichne.kast.protocol.contract.ImpactWitnessItemDocument
import io.github.amichne.kast.protocol.contract.ImpactWitnessSectionDocument
import io.github.amichne.kast.protocol.contract.QueryDiscoveryCountDocument
import io.github.amichne.kast.protocol.contract.QueryResultItemDocument
import io.github.amichne.kast.protocol.contract.QueryResultRowReference
import io.github.amichne.kast.query.contract.QueryImpactPlacements
import io.github.amichne.kast.query.contract.QueryImpactProducerEvidence
import io.github.amichne.kast.query.contract.QueryImpactWitnessEntry
import io.github.amichne.kast.query.contract.QueryImpactWitnessSection
import io.github.amichne.kast.query.contract.QueryRows
import io.github.amichne.kast.relation.contract.ValueFlowTerminal
import io.github.amichne.kast.relation.contract.ValueFlowWorkReceipt

internal fun ImpactWitnessSectionDocument.witnessSection(): QueryImpactWitnessSection =
    when (this) {
        ImpactWitnessSectionDocument.SITE_ACCOUNTING -> QueryImpactWitnessSection.SITE_ACCOUNTING
        ImpactWitnessSectionDocument.FINDINGS -> QueryImpactWitnessSection.FINDINGS
        ImpactWitnessSectionDocument.PRODUCERS -> QueryImpactWitnessSection.PRODUCERS
        ImpactWitnessSectionDocument.MODELS -> QueryImpactWitnessSection.MODELS
        ImpactWitnessSectionDocument.NATIVE_READS -> QueryImpactWitnessSection.NATIVE_READS
        ImpactWitnessSectionDocument.READ_REJECTIONS -> QueryImpactWitnessSection.READ_REJECTIONS
    }

internal fun QueryImpactWitnessSection.witnessDocument(): ImpactWitnessSectionDocument =
    when (this) {
        QueryImpactWitnessSection.SITE_ACCOUNTING -> ImpactWitnessSectionDocument.SITE_ACCOUNTING
        QueryImpactWitnessSection.FINDINGS -> ImpactWitnessSectionDocument.FINDINGS
        QueryImpactWitnessSection.PRODUCERS -> ImpactWitnessSectionDocument.PRODUCERS
        QueryImpactWitnessSection.MODELS -> ImpactWitnessSectionDocument.MODELS
        QueryImpactWitnessSection.NATIVE_READS -> ImpactWitnessSectionDocument.NATIVE_READS
        QueryImpactWitnessSection.READ_REJECTIONS -> ImpactWitnessSectionDocument.READ_REJECTIONS
    }

internal fun QueryRows.ImpactWitness.projectWitnessItems(
    originalRowIds: List<QueryResultRowReference>? = null,
    originalPathRowIds: List<QueryResultRowReference>? = null,
): QueryProjection<QueryResultItemDocument> {
    if (view.section == QueryImpactWitnessSection.FINDINGS && !hasOriginalFindingLinks(originalRowIds))
        return QueryProjection.Rejected
    if (view.section == QueryImpactWitnessSection.SITE_ACCOUNTING && !hasOriginalSiteLinks(originalPathRowIds))
        return QueryProjection.Rejected
    val result = mutableListOf<QueryResultItemDocument>()
    for ((index, record) in values.withIndex()) {
        val document =
            record.evidence.impactDocument(originalRowIds?.getOrNull(index), originalPathRowIds, view.ledger.placements)
        val projected =
            count(record.ordinal.value).impactZip(document).impactMap { (ordinal, witness) ->
                QueryResultItemDocument.ImpactWitness(
                    ImpactWitnessItemDocument(view.section.witnessDocument(), ordinal, witness)
                )
            }
        when (projected) {
            is Refinement.Refined -> result += projected.value
            is Refinement.Rejected -> return QueryProjection.ImpactRejected(projected.failure)
        }
    }
    return QueryProjection.Projected(result)
}

private fun QueryRows.ImpactWitness.hasOriginalSiteLinks(rowIds: List<QueryResultRowReference>?): Boolean {
    if (rowIds == null || rowIds.size != view.ledger.paths.size || rowIds.distinct().size != rowIds.size) return false
    return values.all { record ->
        val evidence = record.evidence
        evidence is QueryImpactWitnessEntry.SiteAccounting &&
            evidence.accounting.requestedSiteOrdinal == record.ordinal &&
            view.ledger.siteAccounting.getOrNull(record.ordinal.value) === evidence.accounting
    }
}

private fun QueryRows.ImpactWitness.hasOriginalFindingLinks(rowIds: List<QueryResultRowReference>?): Boolean {
    if (rowIds == null || rowIds.size != values.size) return false
    return values.withIndex().all { (index, record) ->
        val evidence = record.evidence
        evidence is QueryImpactWitnessEntry.Finding &&
            record.ordinal.value == view.firstOrdinal.value + index &&
            evidence.finding.pathOrdinal.value == record.ordinal.value &&
            evidence.finding.path === view.ledger.paths[record.ordinal.value]
    }
}

private fun QueryImpactWitnessEntry.impactDocument(
    originalRowId: QueryResultRowReference?,
    originalPathRowIds: List<QueryResultRowReference>?,
    placements: QueryImpactPlacements,
): ImpactProjected<ImpactWitnessDocument> =
    when (this) {
        is QueryImpactWitnessEntry.SiteAccounting ->
            accounting.siteAccountingDocument(originalPathRowIds).impactMap(ImpactWitnessDocument::SiteAccounting)
        is QueryImpactWitnessEntry.Finding ->
            if (originalRowId == null) Refinement.Rejected(ImpactPathProjectionFailure.DOMAIN_PROJECTION_REJECTED)
            else finding.findingDocument(originalRowId, placements).impactMap(ImpactWitnessDocument::Finding)
        is QueryImpactWitnessEntry.Producer -> evidence.projectProducer()
        is QueryImpactWitnessEntry.RepresentationModel ->
            rule.reference.impactDocument().impactZip(rule.impactDocument()).impactMap { (reference, rule) ->
                ImpactWitnessDocument.RepresentationModel(reference, rule)
            }
        is QueryImpactWitnessEntry.PeerBoundaryModel -> boundary.projectPeerModelWitness()
        is QueryImpactWitnessEntry.BoundaryModel ->
            model.reference.impactDocument().impactZip(model.impactDocument()).impactMap { (reference, rule) ->
                ImpactWitnessDocument.BoundaryModel(reference, rule)
            }
        is QueryImpactWitnessEntry.ReadRejected -> projectReadRejection()
        is QueryImpactWitnessEntry.ReviewedTransfer ->
            count(observationOrdinal.value)
                .impactZip(count(transferOrdinal.value))
                .impactZip(transfer.impactDocument())
                .impactMap { (position, transfer) ->
                    ImpactWitnessDocument.ReviewedTransfer(position.first, position.second, transfer)
                }
        is QueryImpactWitnessEntry.CompilerTransfer ->
            count(observationOrdinal.value)
                .impactZip(count(transferOrdinal.value))
                .impactZip(transfer.impactDocument())
                .impactMap { (position, transfer) ->
                    ImpactWitnessDocument.CompilerTransfer(position.first, position.second, transfer)
                }
        is QueryImpactWitnessEntry.FlowObligation ->
            count(observationOrdinal.value)
                .impactZip(count(obligationOrdinal.value))
                .impactZip(obligation.site.impactDocument())
                .impactZip(obligation.evidence.impactDocument())
                .impactMap { (observed, evidence) ->
                    ImpactWitnessDocument.FlowObligation(
                        observed.first.first,
                        observed.first.second,
                        observed.second,
                        obligation.cause.impactDocument(),
                        evidence,
                    )
                }
        is QueryImpactWitnessEntry.NativeRead -> projectNativeRead()
    }

private fun QueryImpactProducerEvidence.projectProducer(): ImpactProjected<ImpactWitnessDocument> =
    when (this) {
        is QueryImpactProducerEvidence.Invocation ->
            site.impactDocument().impactZip(producer.invocation.impactDocument()).impactMap { (site, invocation) ->
                ImpactWitnessDocument.Producer(site, invocation)
            }
        is QueryImpactProducerEvidence.SiteOnly ->
            site.impactDocument().impactMap(ImpactWitnessDocument::ProducerSiteOnly)
    }

private fun count(raw: Int) = count(raw.toLong())

private fun count(raw: Long): ImpactProjected<QueryDiscoveryCountDocument> =
    QueryDiscoveryCountDocument.parse(raw).impactFailure(ImpactPathProjectionFailure::Count)

private fun QueryImpactWitnessEntry.ReadRejected.projectReadRejection(): ImpactProjected<ImpactWitnessDocument> =
    rejection.impactDocument().impactZip(receipts.impactEach { it.receiptDocument() }).impactMap { (rejection, receipts)
        ->
        ImpactWitnessDocument.ReadRejection(rejection, receipts)
    }

private fun QueryImpactWitnessEntry.NativeRead.projectNativeRead(): ImpactProjected<ImpactWitnessDocument> =
    count(observation.reviewedTransfers.size)
        .impactZip(observation.stringConstructions.impactEach { it.impactDocument() })
        .impactThen { (reviewed, constructions) ->
            observation.receipts
                .impactEach { it.receiptDocument() }
                .impactThen { receipts ->
                    observation.source.impactDocument().impactZip(observation.domain.impactDocument()).impactThen {
                        (source, domain) ->
                        count(observationOrdinal.value)
                            .impactZip(count(observation.examinedWorkUnits.value))
                            .impactZip(count(observation.retainedBytes))
                            .impactZip(count(observation.transfers.size))
                            .impactZip(count(observation.obligations.size))
                            .impactMap { (counts, obligations) ->
                                ImpactWitnessDocument.NativeRead(
                                    counts.first.first.first,
                                    source,
                                    domain,
                                    counts.first.first.second,
                                    counts.first.second,
                                    when (observation.terminal) {
                                        ValueFlowTerminal.SupportedDomainExhausted ->
                                            ImpactNativeObservationTerminalDocument.SUPPORTED_DOMAIN_EXHAUSTED
                                        ValueFlowTerminal.Unresolved ->
                                            ImpactNativeObservationTerminalDocument.UNRESOLVED
                                        ValueFlowTerminal.ResourceSuspended ->
                                            ImpactNativeObservationTerminalDocument.RESOURCE_SUSPENDED
                                    },
                                    counts.second,
                                    obligations,
                                    receipts,
                                    reviewed,
                                    constructions,
                                )
                            }
                    }
                }
        }

private fun ValueFlowWorkReceipt.receiptDocument(): ImpactProjected<ImpactNativeReadReceiptDocument> =
    domain
        .impactDocument()
        .impactZip(count(examinedWorkUnits.value))
        .impactZip(count(returnedResults.value))
        .impactZip(count(returnedBytes.value))
        .impactMap { (counts, bytes) ->
            ImpactNativeReadReceiptDocument(counts.first.first, counts.first.second, counts.second, bytes)
        }
