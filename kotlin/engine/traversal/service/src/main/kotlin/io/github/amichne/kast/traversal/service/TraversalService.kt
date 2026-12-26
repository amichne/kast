package io.github.amichne.kast.traversal.service

import io.github.amichne.kast.kernel.Refinement
import io.github.amichne.kast.relation.contract.RelationIncompleteCoverage
import io.github.amichne.kast.relation.contract.RelationLimitation
import io.github.amichne.kast.relation.contract.RelationReadResult
import io.github.amichne.kast.traversal.contract.TraversalCheckpoint
import io.github.amichne.kast.traversal.contract.TraversalContinuation
import io.github.amichne.kast.traversal.contract.TraversalExpansionRemainder
import io.github.amichne.kast.traversal.contract.TraversalFrontierEntry
import io.github.amichne.kast.traversal.contract.TraversalLimitation
import io.github.amichne.kast.traversal.contract.TraversalNode
import io.github.amichne.kast.traversal.contract.TraversalOperations
import io.github.amichne.kast.traversal.contract.TraversalPartialExpansion
import io.github.amichne.kast.traversal.contract.TraversalPendingRead
import io.github.amichne.kast.traversal.contract.TraversalPendingState
import io.github.amichne.kast.traversal.contract.TraversalPlan
import io.github.amichne.kast.traversal.contract.TraversalPosition
import io.github.amichne.kast.traversal.contract.TraversalRecord
import io.github.amichne.kast.traversal.contract.TraversalRejection
import io.github.amichne.kast.traversal.contract.TraversalResult
import io.github.amichne.kast.traversal.contract.TraversalScopeExclusion
import io.github.amichne.kast.traversal.contract.TraversalStrategy

/** Deterministic breadth-first engine behind the query walk stage. */
class TraversalService internal constructor(private val reader: OneHopRelationReader) : TraversalOperations {
    override suspend fun run(plan: TraversalPlan): TraversalResult {
        val checkpoint =
            when (val position = plan.position) {
                TraversalPosition.Start -> TraversalCheckpoint.initial(plan)
                is TraversalPosition.Resume -> position.continuation.checkpoint
            }
        if (checkpoint.identity != plan.identity) {
            return TraversalResult.Rejected(TraversalRejection.TraversalContractViolation)
        }
        val state = MutableTraversalState.from(checkpoint)
        val accounting = TraversalAccounting(inheritedOmissions = checkpoint.retainedOmissions)

        while (true) {
            val work =
                when (val available = state.peek()) {
                    TraversalWorkAvailability.Exhausted ->
                        return if (state.terminalRelationLimitations.isEmpty()) {
                            complete(plan, accounting)
                        } else {
                            terminalIncomplete(
                                plan,
                                accounting,
                                setOf(TraversalLimitation.ONE_HOP_INCOMPLETE),
                                state.terminalRelationLimitations,
                            )
                        }
                    is TraversalWorkAvailability.Ready -> available
                }
            val readBudget =
                when (val admission = admitTraversalRead(plan, work.entry, accounting)) {
                    is TraversalReadAdmission.Admitted -> admission.budget
                    TraversalReadAdmission.RequestedBoundaryReached -> {
                        val _ = state.begin(work)
                        state.pending = TraversalPendingState.None
                        continue
                    }
                    is TraversalReadAdmission.Limited ->
                        return resumable(
                            plan,
                            state,
                            accounting,
                            state.limitationsWith(admission.limitation),
                            state.terminalRelationLimitations,
                        )
                    TraversalReadAdmission.Rejected ->
                        return TraversalResult.Rejected(TraversalRejection.TraversalContractViolation)
                }

            val entry = state.begin(work)
            val request =
                OneHopRelationRequest(
                    node = entry.node,
                    meaning = entry.meaning,
                    scope = plan.scope,
                    budget = readBudget,
                    position = work.position,
                    expansion = plan.expansion,
                )
            val read =
                when (val outcome = reader.read(request)) {
                    is OneHopRelationRead.Completed -> outcome
                    OneHopRelationRead.Rejected ->
                        return TraversalResult.Rejected(TraversalRejection.ReaderContractViolation)
                }
            val timeOverrun = !request.budget.resources.permitsElapsedMillis(read.elapsedMillis.value)
            val relationResult =
                when (val result = read.result) {
                    is RelationReadResult.SourceRootsNotImported ->
                        return TraversalResult.SourceRootsNotImported(result.roots)
                    is RelationReadResult.OfSubject -> result
                }
            val (batch, imported) =
                when (relationResult) {
                    is RelationReadResult.Complete -> relationResult.batch to relationResult.imported
                    is RelationReadResult.Qualified -> relationResult.batch to relationResult.imported
                    is RelationReadResult.Rejected ->
                        return TraversalResult.Rejected(TraversalRejection.OneHopRejected(relationResult.reason))
                }
            accounting.expansions += imported
            if (admitTraversalBatch(request, batch) == ReaderBatchAdmission.Rejected) {
                return TraversalResult.Rejected(TraversalRejection.ReaderContractViolation)
            }
            val nextDepth =
                when (val next = entry.depth.next()) {
                    is Refinement.Refined -> next.value
                    is Refinement.Rejected ->
                        return terminalIncomplete(
                            plan,
                            accounting,
                            state.limitationsWith(TraversalLimitation.DEPTH_REPRESENTATION_EXHAUSTED),
                            state.terminalRelationLimitations,
                        )
                }
            val records = mutableListOf<TraversalRecord>()
            for (fact in batch.facts) {
                val record =
                    when (
                        val projected =
                            TraversalRecord.create(
                                plan,
                                entry.node.fingerprint,
                                nextDepth,
                                fact,
                            )
                    ) {
                        is Refinement.Refined -> projected.value
                        is Refinement.Rejected ->
                            return TraversalResult.Rejected(TraversalRejection.ReaderContractViolation)
                    }
                records += record
            }
            accounting.records += records
            for (reference in batch.referenceOccurrences) {
                when (
                    val observed =
                        io.github.amichne.kast.traversal.contract.TraversalReferenceObservation.create(
                            plan,
                            entry,
                            reference,
                        )
                ) {
                    is Refinement.Refined -> accounting.referenceOccurrences += observed.value
                    is Refinement.Rejected ->
                        return TraversalResult.Rejected(TraversalRejection.ReaderContractViolation)
                }
            }
            for (exclusion in batch.scopeExclusions) {
                when (val observed = TraversalScopeExclusion.create(plan, entry, exclusion)) {
                    is Refinement.Refined -> accounting.scopeExclusions += observed.value
                    is Refinement.Rejected ->
                        return TraversalResult.Rejected(TraversalRejection.ReaderContractViolation)
                }
            }
            for (exclusion in batch.callbackObservations) {
                when (
                    val observed =
                        io.github.amichne.kast.traversal.contract.TraversalCallbackObservation.create(
                            plan,
                            entry,
                            exclusion,
                        )
                ) {
                    is Refinement.Refined -> accounting.callbackObservations += observed.value
                    is Refinement.Rejected ->
                        return TraversalResult.Rejected(TraversalRejection.ReaderContractViolation)
                }
            }
            when (val retained = accounting.retainReadCompletion(plan, entry, batch, read.elapsedMillis)) {
                is Refinement.Refined -> Unit
                is Refinement.Rejected -> return TraversalResult.Rejected(retained.failure)
            }
            for (record in records) {
                val node =
                    when (val related = TraversalNode.related(plan, record.related)) {
                        is Refinement.Refined -> related.value
                        is Refinement.Rejected ->
                            return TraversalResult.Rejected(TraversalRejection.ReaderContractViolation)
                    }
                val frontier =
                    when (val admitted = TraversalFrontierEntry.allFor(plan, node, nextDepth)) {
                        is Refinement.Refined -> admitted.value
                        is Refinement.Rejected ->
                            return TraversalResult.Rejected(TraversalRejection.TraversalContractViolation)
                    }
                frontier.forEach(state::enqueue)
            }

            when (relationResult) {
                is RelationReadResult.Complete -> state.pending = TraversalPendingState.None
                is RelationReadResult.Qualified -> {
                    val coverage = relationResult.coverage
                    val remainder =
                        if (
                            coverage !is RelationIncompleteCoverage.Resumable ||
                                plan.strategy is TraversalStrategy.BoundedFanOut
                        )
                            TraversalExpansionRemainder.NOT_EXPLORED
                        else TraversalExpansionRemainder.CONTINUATION_RETAINED
                    when (
                        val partial =
                            TraversalPartialExpansion.create(
                                plan,
                                entry,
                                relationResult,
                                remainder,
                            )
                    ) {
                        is Refinement.Refined -> {
                            accounting.partialExpansions += partial.value
                            state.retainOmissions(partial.value)
                        }
                        is Refinement.Rejected ->
                            return TraversalResult.Rejected(TraversalRejection.ReaderContractViolation)
                    }

                    if (
                        coverage !is RelationIncompleteCoverage.Resumable ||
                            plan.strategy is TraversalStrategy.BoundedFanOut
                    ) {
                        state.pending = TraversalPendingState.None
                        state.terminalRelationLimitations += coverage.limitations
                    } else {
                        val continuation = coverage.continuation
                        val pending =
                            when (
                                val pending =
                                    TraversalPendingRead.create(
                                        plan,
                                        entry,
                                        continuation,
                                    )
                            ) {
                                is Refinement.Refined -> pending.value
                                is Refinement.Rejected ->
                                    return TraversalResult.Rejected(TraversalRejection.ReaderContractViolation)
                            }
                        state.pending = TraversalPendingState.active(pending)
                        return resumable(
                            plan = plan,
                            state = state,
                            accounting = accounting,
                            limitations =
                                setOf(TraversalLimitation.ONE_HOP_INCOMPLETE) +
                                    if (timeOverrun) setOf(TraversalLimitation.TIME_LIMIT_REACHED) else emptySet(),
                            relationLimitations =
                                state.terminalRelationLimitations + relationResult.coverage.limitations,
                        )
                    }
                }
                is RelationReadResult.Rejected ->
                    return TraversalResult.Rejected(TraversalRejection.OneHopRejected(relationResult.reason))
            }
            if (timeOverrun) return timeLimited(plan, state, accounting)
        }
    }

    private fun timeLimited(
        plan: TraversalPlan,
        state: MutableTraversalState,
        accounting: TraversalAccounting,
    ): TraversalResult {
        val limitations = state.limitationsWith(TraversalLimitation.TIME_LIMIT_REACHED)
        val exhausted =
            when (val available = state.peek()) {
                TraversalWorkAvailability.Exhausted -> true
                is TraversalWorkAvailability.Ready ->
                    admitTraversalRead(plan, available.entry, accounting) ==
                        TraversalReadAdmission.RequestedBoundaryReached
            }
        return if (exhausted) {
            terminalIncomplete(
                plan = plan,
                accounting = accounting,
                limitations = limitations,
                relationLimitations = state.terminalRelationLimitations,
            )
        } else {
            resumable(
                plan = plan,
                state = state,
                accounting = accounting,
                limitations = limitations,
                relationLimitations = state.terminalRelationLimitations,
            )
        }
    }

    /**
     * Proof transition: `(TraversalPlan, exhausted engine state, accounting) -> TraversalResult`.
     *
     * Establishes deterministic frontier exhaustion under complete one-hop coverage. Any internal page inconsistency
     * closes as [TraversalRejection.TraversalContractViolation].
     */
    private fun complete(
        plan: TraversalPlan,
        accounting: TraversalAccounting,
    ): TraversalResult =
        when (val page = accounting.page(plan)) {
            is Refinement.Refined -> TraversalResult.complete(page.value)
            is Refinement.Rejected -> TraversalResult.Rejected(TraversalRejection.TraversalContractViolation)
        }

    /**
     * Proof transition: `(TraversalPlan, stopped engine state, accounting, limitation) -> TraversalResult`.
     *
     * Establishes deterministic resumable partial evidence with non-empty closed limitations. Checkpoint, continuation,
     * page, or qualification rejection closes as [TraversalRejection.TraversalContractViolation].
     */
    private fun resumable(
        plan: TraversalPlan,
        state: MutableTraversalState,
        accounting: TraversalAccounting,
        limitations: Set<TraversalLimitation>,
        relationLimitations: Set<RelationLimitation>,
    ): TraversalResult {
        val page =
            when (val admitted = accounting.page(plan)) {
                is Refinement.Refined -> admitted.value
                is Refinement.Rejected -> return TraversalResult.Rejected(TraversalRejection.TraversalContractViolation)
            }
        if (accounting.expandedFrontier == 0) {
            return terminalIncomplete(
                plan,
                accounting,
                limitations + TraversalLimitation.NO_PROGRESS,
                relationLimitations,
            )
        }
        val checkpoint =
            when (
                val admitted =
                    TraversalCheckpoint.create(
                        plan,
                        state.frontierSnapshot(),
                        state.visited,
                        state.pending,
                        state.terminalRelationLimitations,
                        page.progress,
                        state.retainedOmissions,
                    )
            ) {
                is Refinement.Refined -> admitted.value
                is Refinement.Rejected -> return TraversalResult.Rejected(TraversalRejection.TraversalContractViolation)
            }
        val continuation =
            when (val issued = TraversalContinuation.issue(plan, checkpoint)) {
                is Refinement.Refined -> issued.value
                is Refinement.Rejected -> return TraversalResult.Rejected(TraversalRejection.TraversalContractViolation)
            }
        return when (
            val result =
                TraversalResult.qualifiedResumable(
                    page,
                    limitations,
                    relationLimitations,
                    continuation,
                )
        ) {
            is Refinement.Refined -> result.value
            is Refinement.Rejected -> TraversalResult.Rejected(TraversalRejection.TraversalContractViolation)
        }
    }

    /** Terminal one-hop incompleteness is explicit and cannot manufacture resumable work. */
    private fun terminalIncomplete(
        plan: TraversalPlan,
        accounting: TraversalAccounting,
        limitations: Set<TraversalLimitation>,
        relationLimitations: Set<RelationLimitation>,
    ): TraversalResult {
        val page =
            when (val admitted = accounting.page(plan)) {
                is Refinement.Refined -> admitted.value
                is Refinement.Rejected -> return TraversalResult.Rejected(TraversalRejection.TraversalContractViolation)
            }
        return when (
            val result =
                TraversalResult.qualifiedTerminal(
                    page,
                    limitations,
                    relationLimitations,
                )
        ) {
            is Refinement.Refined -> result.value
            is Refinement.Rejected -> TraversalResult.Rejected(TraversalRejection.TraversalContractViolation)
        }
    }
}
