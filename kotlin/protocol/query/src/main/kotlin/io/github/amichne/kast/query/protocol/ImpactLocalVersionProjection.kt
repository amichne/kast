package io.github.amichne.kast.query.protocol

import io.github.amichne.kast.kernel.Refinement
import io.github.amichne.kast.protocol.contract.ImpactCapturedAssignmentDocument
import io.github.amichne.kast.protocol.contract.ImpactLocalLifetimeEndDocument
import io.github.amichne.kast.protocol.contract.ImpactLocalOriginDocument
import io.github.amichne.kast.protocol.contract.ImpactLocalVersionDocument
import io.github.amichne.kast.relation.contract.ValueCapturedAssignment
import io.github.amichne.kast.relation.contract.ValueLocalVersion

internal fun ValueLocalVersion.impactDocument(): ImpactProjected<ImpactLocalVersionDocument> =
    when (this) {
        ValueLocalVersion.Unversioned -> Refinement.Refined(ImpactLocalVersionDocument.Unversioned)
        is ValueLocalVersion.Defined -> impactDocument()
    }

internal fun ValueLocalVersion.Defined.impactDocument(): ImpactProjected<ImpactLocalVersionDocument.Defined> =
    declaration
        .impactDocument()
        .impactZip(block.impactDocument())
        .impactZip(definition.impactDocument())
        .impactZip(rhs.impactDocument())
        .impactZip(end.impactDocument())
        .impactZip(origin.impactDocument())
        .impactMap { (lifetime, origin) ->
            val (definitionState, end) = lifetime
            val (position, rhs) = definitionState
            val (owner, definition) = position
            ImpactLocalVersionDocument.Defined(
                declaration = owner.first,
                block = owner.second,
                definition = definition,
                rhs = rhs,
                end = end,
                origin = origin,
            )
        }

internal fun ValueCapturedAssignment.impactDocument(): ImpactProjected<ImpactCapturedAssignmentDocument> =
    declaration
        .impactDocument()
        .impactZip(assignment.impactDocument())
        .impactZip(producer.impactDocument())
        .impactMap { (local, producer) -> ImpactCapturedAssignmentDocument(local.first, local.second, producer) }

private fun ValueLocalVersion.Origin.impactDocument(): ImpactProjected<ImpactLocalOriginDocument> =
    when (this) {
        ValueLocalVersion.Origin.StraightLine -> Refinement.Refined(ImpactLocalOriginDocument.StraightLine)
        is ValueCapturedAssignment -> impactDocument()
    }

private fun ValueLocalVersion.End.impactDocument(): ImpactProjected<ImpactLocalLifetimeEndDocument> =
    when (this) {
        is ValueLocalVersion.End.CapturedWrite ->
            write.impactDocument().impactMap(ImpactLocalLifetimeEndDocument::CapturedWrite)
        is ValueLocalVersion.End.BlockEnd -> range.impactDocument().impactMap(ImpactLocalLifetimeEndDocument::BlockEnd)
        is ValueLocalVersion.End.NextWrite ->
            range.impactDocument().impactZip(rhs.impactDocument()).impactMap { (range, rhs) ->
                ImpactLocalLifetimeEndDocument.NextWrite(range, rhs)
            }
    }
