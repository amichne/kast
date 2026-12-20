package io.github.amichne.kast.query.contract

import io.github.amichne.kast.relation.contract.BoundaryArrival
import io.github.amichne.kast.relation.contract.BoundaryModel
import io.github.amichne.kast.relation.contract.ConsumerRepresentationEvidence
import io.github.amichne.kast.relation.contract.RepresentationEvidence
import io.github.amichne.kast.relation.contract.RepresentationHistory
import io.github.amichne.kast.relation.contract.RepresentationModelApplication
import io.github.amichne.kast.relation.contract.RepresentationRule
import io.github.amichne.kast.relation.contract.ReviewedDistinctStringKeys
import io.github.amichne.kast.relation.contract.ReviewedEntryKeyEvidence
import io.github.amichne.kast.relation.contract.ReviewedGroupBucket
import io.github.amichne.kast.relation.contract.ReviewedGroupCallbacks
import io.github.amichne.kast.relation.contract.ReviewedInputEntryOrigin
import io.github.amichne.kast.relation.contract.ReviewedMapEntryCorrelation
import io.github.amichne.kast.relation.contract.ReviewedMapEntryFamily
import io.github.amichne.kast.relation.contract.ReviewedMapEntryOrigin
import io.github.amichne.kast.relation.contract.ReviewedMappedEntryOrigin
import io.github.amichne.kast.relation.contract.ReviewedPreservedKeyOrigin
import io.github.amichne.kast.relation.contract.ReviewedTupleOrigin
import io.github.amichne.kast.relation.contract.ReviewedValueTransfer
import io.github.amichne.kast.relation.contract.ValueCapturedAssignment
import io.github.amichne.kast.relation.contract.ValueCondition
import io.github.amichne.kast.relation.contract.ValueConditions
import io.github.amichne.kast.relation.contract.ValueFlowStep
import io.github.amichne.kast.relation.contract.ValueFormalPosition
import io.github.amichne.kast.relation.contract.ValueInvocation
import io.github.amichne.kast.relation.contract.ValueLocalVersion
import io.github.amichne.kast.relation.contract.ValueLoopProtocol
import io.github.amichne.kast.relation.contract.ValueLoopTransfer
import io.github.amichne.kast.relation.contract.ValuePathSegment
import io.github.amichne.kast.relation.contract.ValueRole
import io.github.amichne.kast.relation.contract.ValueSite
import io.github.amichne.kast.relation.contract.ValueSourceOperation
import io.github.amichne.kast.relation.contract.ValueSourceTransfer
import io.github.amichne.kast.relation.contract.ValueTransfer
import io.github.amichne.kast.relation.contract.ValueTransferEvidence
import io.github.amichne.kast.workspace.contract.SemanticReadAuthority

/** The single query store admits one current authority; a model cannot merge independent repository epochs. */
internal fun QueryImpactPath.hasForeignBasis(lease: SemanticReadAuthority): Boolean {
    val peer = terminal as? QueryImpactTerminal.Unresolved.PeerContinuation
    return if (peer == null) ordinaryPathHasForeignBasis(lease) else peerPathHasForeignBasis(lease, peer)
}

private fun QueryImpactPath.ordinaryPathHasForeignBasis(lease: SemanticReadAuthority): Boolean =
    producer.hasForeignBasis(lease) ||
        steps.any { it.hasForeignBasis(lease) } ||
        when (val current = representation) {
            QueryImpactRepresentation.NotModeled -> false
            is QueryImpactRepresentation.Present -> current.evidence.hasForeignBasis(lease)
        } ||
        terminal.hasForeignBasis(lease)

private fun QueryImpactPath.peerPathHasForeignBasis(
    lease: SemanticReadAuthority,
    peer: QueryImpactTerminal.Unresolved.PeerContinuation,
): Boolean {
    val last = steps.lastOrNull() as? QueryImpactStep.ModeledBoundary ?: return true
    if (
        producer.hasForeignBasis(lease) ||
            steps.dropLast(1).any { it.hasForeignBasis(lease) } ||
            peer.boundary.model.source.site.hasForeignBasis(lease)
    )
        return true
    if (
        peer.boundary.admitConnection(last.connection) is io.github.amichne.kast.kernel.Refinement.Rejected ||
            last.connection != peer.connection
    )
        return true
    return when (val current = representation) {
        QueryImpactRepresentation.NotModeled -> false
        is QueryImpactRepresentation.Present -> current.evidence.peerEvidenceHasForeignBasis(lease, peer)
    }
}

private fun RepresentationEvidence.peerEvidenceHasForeignBasis(
    lease: SemanticReadAuthority,
    peer: QueryImpactTerminal.Unresolved.PeerContinuation,
): Boolean =
    site != peer.site ||
        site.hasForeignBasis(peer.boundary.target.acquisition.completedAuthority) ||
        branches.any { branch ->
            branch.history.withIndex().any { (index, history) ->
                if (index != branch.history.lastIndex) history.hasForeignBasis(lease)
                else
                    history !is RepresentationHistory.BoundaryModel ||
                        history.reference != peer.boundary.model.reference ||
                        history.source != peer.connection.source.reference ||
                        history.target != peer.connection.target.reference
            }
        }

internal fun ValueSite.hasForeignBasis(lease: SemanticReadAuthority): Boolean =
    enclosing.lease != lease ||
        localVersion.hasForeignBasis(lease) ||
        executionOwner.enclosing.lease != lease ||
        executionOwner.basis != lease.identity ||
        valuePath.segments.any { it.hasForeignBasis(lease) } ||
        callStack.frames.any { it.hasForeignBasis(lease) } ||
        conditions.hasForeignBasis(lease) ||
        when (val current = role) {
            is ValueRole.StringConversionResult -> current.invocation.hasForeignBasis(lease)
            is ValueRole.LoopResult -> current.result.protocol.hasForeignBasis(lease)
            is ValueRole.Argument -> current.call.hasForeignBasis(lease)
            is ValueRole.Receiver -> current.call.hasForeignBasis(lease)
            is ValueRole.Formal ->
                when (val position = current.position) {
                    is ValueFormalPosition.Parameter -> position.parameter.callable.lease != lease
                    is ValueFormalPosition.Receiver -> false
                }
            ValueRole.ExpressionResult,
            ValueRole.LocalBinding,
            ValueRole.LocalRead,
            ValueRole.Return,
            ValueRole.PropertyAssignment -> false
        }

private fun ValueLocalVersion.hasForeignBasis(lease: SemanticReadAuthority): Boolean =
    when (this) {
        ValueLocalVersion.Unversioned -> false
        is ValueLocalVersion.Defined ->
            execution.enclosing.lease != lease ||
                (origin as? ValueCapturedAssignment)?.producer?.hasForeignBasis(lease) == true ||
                (end as? ValueLocalVersion.End.CapturedWrite)?.write?.producer?.hasForeignBasis(lease) == true
    }

private fun ValueConditions.hasForeignBasis(lease: SemanticReadAuthority): Boolean = facts.any { condition ->
    val origin = condition.origin
    (condition is ValueCondition.StableLocal && condition.version.hasForeignBasis(lease)) ||
        origin.execution.enclosing.lease != lease ||
        origin.basis != lease.identity ||
        origin.valuePath.segments.any { it.hasForeignBasis(lease) } ||
        origin.callStack.frames.any { it.hasForeignBasis(lease) }
}

internal fun ValueInvocation.hasForeignBasis(lease: SemanticReadAuthority): Boolean =
    enclosing.lease != lease ||
        callable.lease != lease ||
        executionOwner.enclosing.lease != lease ||
        executionOwner.basis != lease.identity

internal fun RepresentationRule.hasForeignBasis(lease: SemanticReadAuthority): Boolean =
    when (this) {
        is RepresentationRule.Origin -> output.endpoint.lease != lease
        is RepresentationRule.Transfer -> input.endpoint.lease != lease || output.endpoint.lease != lease
        is RepresentationRule.Transformation -> input.endpoint.lease != lease || output.endpoint.lease != lease
        is RepresentationRule.ConsumerExpectation -> input.endpoint.lease != lease
    }

private fun RepresentationModelApplication.hasForeignBasis(lease: SemanticReadAuthority): Boolean =
    source.hasForeignBasis(lease) ||
        target.hasForeignBasis(lease) ||
        invocation.hasForeignBasis(lease) ||
        when (this) {
            is RepresentationModelApplication.Transfer -> rule.hasForeignBasis(lease)
            is RepresentationModelApplication.Transformation -> rule.hasForeignBasis(lease)
        }

private fun BoundaryArrival.hasForeignBasis(lease: SemanticReadAuthority): Boolean =
    source.site.hasForeignBasis(lease) ||
        when (this) {
            is BoundaryArrival.Connected ->
                target.site.hasForeignBasis(lease) || model.source.site.hasForeignBasis(lease)
            is BoundaryArrival.Terminal -> model.source.site.hasForeignBasis(lease)
            is BoundaryArrival.Unresolved -> false
        } ||
        obligations.any { it.position.site.hasForeignBasis(lease) }

internal fun QueryImpactStep.hasForeignBasis(lease: SemanticReadAuthority): Boolean =
    when (this) {
        is QueryImpactStep.Compiler -> transfer.hasForeignBasis(lease)
        is QueryImpactStep.ReviewedLibrary -> transfer.hasForeignBasis(lease)
        is QueryImpactStep.ModeledRepresentation -> application.hasForeignBasis(lease)
        is QueryImpactStep.ModeledBoundary -> connection.hasForeignBasis(lease)
    }

private fun RepresentationEvidence.hasForeignBasis(lease: SemanticReadAuthority): Boolean =
    site.hasForeignBasis(lease) || branches.any { branch -> branch.history.any { it.hasForeignBasis(lease) } }

private fun RepresentationHistory.hasForeignBasis(lease: SemanticReadAuthority): Boolean =
    when (this) {
        is RepresentationHistory.Origin ->
            output.hasForeignBasis(lease) || invocation.hasForeignBasis(lease) || rule.hasForeignBasis(lease)
        is RepresentationHistory.CompilerTransfer -> transfer.hasForeignBasis(lease)
        is RepresentationHistory.ReviewedTransfer -> transfer.hasForeignBasis(lease)
        is RepresentationModelApplication -> hasForeignBasis(lease)
        is RepresentationHistory.Unmodeled -> source.basis != lease.identity || target.basis != lease.identity
        is RepresentationHistory.BoundaryModel -> source.basis != lease.identity || target.basis != lease.identity
    }

private fun QueryImpactTerminal.hasForeignBasis(lease: SemanticReadAuthority): Boolean =
    (this !is QueryImpactTerminal.Unresolved.PeerContinuation && site.hasForeignBasis(lease)) ||
        when (this) {
            is QueryImpactTerminal.Consumer ->
                evidence.rule.hasForeignBasis(lease) ||
                    when (val consumer = evidence) {
                        is ConsumerRepresentationEvidence.Satisfied -> consumer.evidence.hasForeignBasis(lease)
                        is ConsumerRepresentationEvidence.Different -> consumer.evidence.hasForeignBasis(lease)
                        is ConsumerRepresentationEvidence.Unknown -> consumer.evidence.hasForeignBasis(lease)
                    }
            is QueryImpactTerminal.ModeledTerminal -> boundary.hasForeignBasis(lease)
            is QueryImpactTerminal.Unresolved.ExecutionStop ->
                when (val cutoff = stop) {
                    is QueryImpactExecutionStop.Cycle ->
                        cutoff.producer.hasForeignBasis(lease) || cutoff.prefix.any { it.hasForeignBasis(lease) }
                    is QueryImpactExecutionStop.CheckpointCapacity -> cutoff.source.hasForeignBasis(lease)
                }
            is QueryImpactTerminal.Unresolved.ReadRejected -> rejection.source.hasForeignBasis(lease)
            is QueryImpactTerminal.Unresolved.Flow -> obligation.hasForeignBasis(lease)
            is QueryImpactTerminal.Unresolved.Boundary -> boundary.hasForeignBasis(lease)
            is QueryImpactTerminal.Unresolved.PeerContinuation -> boundary.model.source.site.hasForeignBasis(lease)
            is QueryImpactTerminal.SupportedDomainEnd -> observation.domain.subject.lease != lease
            is QueryImpactTerminal.ExplicitScopeExclusion -> exclusion.site.hasForeignBasis(lease)
        }

/** Even unused admitted model declarations and native observations remain authority-bearing retained state. */
internal fun QueryImpactLedger.hasForeignBasis(lease: SemanticReadAuthority): Boolean =
    requestedSites.any { it.site.hasForeignBasis(lease) } ||
        seeds.any { it.hasForeignBasis(lease) } ||
        producerEvidence.any { producer ->
            when (producer) {
                is QueryImpactProducerEvidence.Invocation ->
                    producer.site.hasForeignBasis(lease) || producer.producer.invocation.hasForeignBasis(lease)
                is QueryImpactProducerEvidence.SiteOnly -> producer.site.hasForeignBasis(lease)
            }
        } ||
        readRejections.any { it.source.hasForeignBasis(lease) } ||
        representationModels.any { it.hasForeignBasis(lease) } ||
        admitPeerBoundaries(lease, boundaryModels, peerBoundaries) is
            io.github.amichne.kast.kernel.Refinement.Rejected ||
        observations.any { it.hasForeignBasis(lease) } ||
        paths.any { it.hasForeignBasis(lease) }

internal fun BoundaryModel.hasForeignBasis(lease: SemanticReadAuthority): Boolean =
    source.site.hasForeignBasis(lease) ||
        when (this) {
            is BoundaryModel.Continuation -> target.site.hasForeignBasis(lease)
            is BoundaryModel.Terminal -> false
        }

internal fun ValueFlowStep.hasForeignBasis(lease: SemanticReadAuthority): Boolean =
    source.hasForeignBasis(lease) ||
        domain.subject.lease != lease ||
        transfers.any { it.hasForeignBasis(lease) } ||
        reviewedTransfers.any { it.hasForeignBasis(lease) } ||
        obligations.any { it.hasForeignBasis(lease) }

private fun ValueTransfer.hasForeignBasis(lease: SemanticReadAuthority): Boolean =
    source.hasForeignBasis(lease) || target.hasForeignBasis(lease) || evidence.hasForeignBasis(lease)

private fun ReviewedValueTransfer.hasForeignBasis(lease: SemanticReadAuthority): Boolean =
    source.hasForeignBasis(lease) ||
        target.hasForeignBasis(lease) ||
        binding.enclosing.lease != lease ||
        binding.basis != lease.identity

private fun ValueTransferEvidence.hasForeignBasis(lease: SemanticReadAuthority): Boolean =
    when (val proof = this) {
        is ValueLoopTransfer -> proof.iteration.protocol.hasForeignBasis(lease)
        is io.github.amichne.kast.relation.contract.ValueJavaIntDivision ->
            proof.execution.enclosing.lease != lease || proof.callStack.frames.any { it.hasForeignBasis(lease) }
        is io.github.amichne.kast.relation.contract.ValueIntArithmetic -> proof.basis != lease.identity
        is ValueCapturedAssignment -> producer.hasForeignBasis(lease)
        ValueTransferEvidence.Direct,
        is io.github.amichne.kast.relation.contract.ValueStringContent,
        is ValueTransferEvidence.NormalBranchResult -> false
        is ValueSourceTransfer ->
            when (val operation = proof.operation) {
                is ValueSourceOperation.Enter ->
                    operation.frame.hasForeignBasis(lease) || operation.position.hasForeignBasis(lease)
                is ValueSourceOperation.Return -> operation.frame.hasForeignBasis(lease)
                is ValueSourceOperation.SeedReturn -> operation.frame.hasForeignBasis(lease)
                is ValueSourceOperation.DeclaredCallbackResult ->
                    operation.binding.enclosing.lease != lease || operation.binding.basis != lease.identity
                is ValueSourceOperation.CallbackReturn ->
                    operation.frame.hasForeignBasis(lease) ||
                        operation.invocation.supply.invocation.hasForeignBasis(lease)
                is ValueSourceOperation.CallbackArgumentEntry ->
                    operation.supplierFrame.hasForeignBasis(lease) ||
                        operation.invocation.supply.invocation.hasForeignBasis(lease) ||
                        operation.parameter.callable.lease != lease ||
                        operation.parameter.executionOwner.basis != lease.identity
                is ValueSourceOperation.ReadField -> operation.field.declaration.lease != lease
                is ValueSourceOperation.ConstructField ->
                    operation.call.hasForeignBasis(lease) ||
                        operation.storage.parameter.callable.lease != lease ||
                        operation.storage.field.declaration.lease != lease
            }
    }

private fun ValueFormalPosition.hasForeignBasis(lease: SemanticReadAuthority): Boolean =
    when (this) {
        is ValueFormalPosition.Parameter -> parameter.callable.lease != lease
        is ValueFormalPosition.Receiver -> false
    }

private fun ValueLoopProtocol.hasForeignBasis(lease: SemanticReadAuthority): Boolean =
    listOf(iterator, hasNext, next).any { it.hasForeignBasis(lease) }

private fun ValuePathSegment.hasForeignBasis(lease: SemanticReadAuthority): Boolean =
    when (this) {
        ValuePathSegment.Element -> false
        is ValuePathSegment.Field -> field.declaration.lease != lease
        is ValuePathSegment.PairComponent -> origin.hasForeignBasis(lease)
        is ValuePathSegment.MapEntryComponent -> entry.hasForeignBasis(lease)
    }

private fun ReviewedTupleOrigin.hasForeignBasis(lease: SemanticReadAuthority): Boolean =
    binding.invocation.hasForeignBasis(lease) || callStack.frames.any { it.hasForeignBasis(lease) }

private fun ReviewedMapEntryOrigin.hasForeignBasis(lease: SemanticReadAuthority): Boolean =
    when (this) {
        is ReviewedGroupBucket -> hasForeignBasis(lease)
        is ReviewedMapEntryCorrelation -> hasForeignBasis(lease)
        is ReviewedInputEntryOrigin ->
            family.hasForeignBasis(lease) ||
                receiverExecution.enclosing.lease != lease ||
                receiverExecution.basis != lease.identity
        is ReviewedPreservedKeyOrigin ->
            family.hasForeignBasis(lease) ||
                receiverExecution.enclosing.lease != lease ||
                receiverExecution.basis != lease.identity
        is ReviewedMappedEntryOrigin ->
            family.hasForeignBasis(lease) ||
                returnExecution.enclosing.lease != lease ||
                returnExecution.basis != lease.identity
    }

private fun ReviewedMapEntryFamily.hasForeignBasis(lease: SemanticReadAuthority): Boolean =
    binding.enclosing.lease != lease || basis != lease.identity || callStack.frames.any { it.hasForeignBasis(lease) }

private fun ReviewedMapEntryCorrelation.hasForeignBasis(lease: SemanticReadAuthority): Boolean =
    binding.enclosing.lease != lease ||
        binding.basis != lease.identity ||
        tupleOrigin.hasForeignBasis(lease) ||
        returnExecution.enclosing.lease != lease ||
        returnExecution.basis != lease.identity ||
        callStack.frames.any { it.hasForeignBasis(lease) } ||
        keyEvidence.hasForeignBasis(lease)

private fun ReviewedEntryKeyEvidence.hasForeignBasis(lease: SemanticReadAuthority): Boolean =
    when (this) {
        ReviewedEntryKeyEvidence.Conditional -> false
        is ReviewedEntryKeyEvidence.Distinct -> proof.hasForeignBasis(lease)
    }

private fun ReviewedDistinctStringKeys.hasForeignBasis(lease: SemanticReadAuthority): Boolean =
    input.formal.invocation.hasForeignBasis(lease) ||
        input.arguments.any { it.formal.invocation.hasForeignBasis(lease) } ||
        key.binding.basis != lease.identity ||
        key.binding.enclosing.lease != lease ||
        key.formal.callable.lease != lease ||
        key.formal.executionOwner.basis != lease.identity ||
        key.tupleOrigin.hasForeignBasis(lease) ||
        associationInvocation.hasForeignBasis(lease)

private fun ReviewedGroupBucket.hasForeignBasis(lease: SemanticReadAuthority): Boolean {
    val family = callbacks
    return family.selector.enclosing.lease != lease ||
        basis != lease.identity ||
        (family is ReviewedGroupCallbacks.TransformedElements && family.transform.enclosing.lease != lease) ||
        sourceExecution.enclosing.lease != lease ||
        sourceExecution.basis != lease.identity ||
        callStack.frames.any { it.hasForeignBasis(lease) }
}
