package io.github.amichne.kast.change.protocol.replacement

import io.github.amichne.kast.change.contract.replacement.CallReplacementPlan
import io.github.amichne.kast.change.contract.replacement.PlannedReference
import io.github.amichne.kast.change.contract.replacement.UseText
import io.github.amichne.kast.protocol.contract.BoundedProtocolList
import io.github.amichne.kast.protocol.contract.CallReplacementChangeDocument
import io.github.amichne.kast.protocol.contract.CallReplacementNameDocument
import io.github.amichne.kast.protocol.contract.CallReplacementPlacementDocument
import io.github.amichne.kast.protocol.contract.CallReplacementPlanResult
import io.github.amichne.kast.protocol.contract.CallReplacementResidueDocument
import io.github.amichne.kast.protocol.contract.CallReplacementSiteDocument
import io.github.amichne.kast.protocol.contract.ProtocolOffset
import io.github.amichne.kast.protocol.contract.ProtocolText
import io.github.amichne.kast.protocol.contract.QueryOmissionSampleDocument
import io.github.amichne.kast.protocol.contract.QueryOmissionSamplesDocument
import io.github.amichne.kast.protocol.contract.RuleWaiverTerms
import io.github.amichne.kast.relation.contract.RelationOccurrence
import io.github.amichne.kast.relation.contract.RelationOmissionEvidence

/**
 * The selection holds at most the number of references that one answer can list. [waivers] has the terms of each use
 * that stays for a waiver.
 */
internal fun CallReplacementPlan.document(
    waivers: Map<RelationOccurrence, RuleWaiverTerms>
): CallReplacementPlanResult =
    CallReplacementPlanResult.of(
        summary = summary.text(),
        changes =
            changed
                .map { change ->
                    CallReplacementChangeDocument(
                        site = site(change.occurrence, change.before),
                        before = change.before.text.text(),
                        after = change.after.text(),
                        placement = placement(change),
                    )
                }
                .bounded(),
        unchanged =
            residue
                .map { use ->
                    CallReplacementResidueDocument(
                        site = site(use.occurrence, use.source),
                        text = use.source.text.text(),
                        reason = use.detail.reason.document(),
                        detail = use.detail.document(),
                        waiver = waivers[use.occurrence],
                    )
                }
                .bounded(),
        nameOnly =
            nameOnly
                .map { reference ->
                    CallReplacementNameDocument(
                        reference.kind.document(),
                        reference.occurrence.file.stableValue.text(),
                        ProtocolOffset.parse(reference.occurrence.range.startInclusive).admitted(),
                    )
                }
                .bounded(),
    )

private fun CallReplacementPlan.placement(change: PlannedReference.Changed): CallReplacementPlacementDocument =
    if (changed.any { it !== change && it.holds(change) }) CallReplacementPlacementDocument.INSIDE_CHANGED_CALL
    else CallReplacementPlacementDocument.OUTER

private fun PlannedReference.Changed.holds(other: PlannedReference.Changed): Boolean =
    occurrence.file == other.occurrence.file &&
        before.range.startInclusive <= other.before.range.startInclusive &&
        other.before.range.endExclusive <= before.range.endExclusive

private fun site(occurrence: RelationOccurrence, use: UseText) =
    CallReplacementSiteDocument(
        file = occurrence.file.stableValue.text(),
        line = use.line,
        start = ProtocolOffset.parse(use.range.startInclusive).admitted(),
        end = ProtocolOffset.parse(use.range.endExclusive).admitted(),
    )

internal fun List<RelationOmissionEvidence>.samples(): QueryOmissionSamplesDocument =
    QueryOmissionSamplesDocument.of(
        samples =
            flatMap { omission ->
                omission.samples.locations.map { place ->
                    QueryOmissionSampleDocument(
                        file = place.file.stableValue.text(),
                        start = ProtocolOffset.parse(place.range.startInclusive).admitted(),
                        end = ProtocolOffset.parse(place.range.endExclusive).admitted(),
                        reason = omission.reason.document(),
                    )
                }
            },
        unsampled = sumOf { it.unsampled },
    )

private fun String.text(): ProtocolText = ProtocolText.parse(this).admitted()

internal fun <Value> List<Value>.bounded(): BoundedProtocolList<Value> = BoundedProtocolList.create(this).admitted()
