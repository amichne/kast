package io.github.amichne.kast.query.service

import io.github.amichne.kast.kernel.Refinement
import io.github.amichne.kast.query.contract.ExactQueryStage
import io.github.amichne.kast.query.contract.QueryItemFailure
import io.github.amichne.kast.query.contract.QueryLimitation
import io.github.amichne.kast.query.contract.QueryOccurrence
import io.github.amichne.kast.query.contract.QueryOutputSyntax
import io.github.amichne.kast.query.contract.QueryRelationOmission
import io.github.amichne.kast.query.contract.QuerySymbol
import io.github.amichne.kast.query.contract.QueryWalkArrival
import io.github.amichne.kast.query.contract.QueryWalkObservation
import io.github.amichne.kast.query.contract.merge
import io.github.amichne.kast.relation.contract.RelationLimitation
import io.github.amichne.kast.relation.contract.RelationOmissionEvidence
import io.github.amichne.kast.relation.contract.RelationProviderKind
import io.github.amichne.kast.traversal.contract.TraversalBudget
import io.github.amichne.kast.traversal.contract.TraversalContinuation
import io.github.amichne.kast.traversal.contract.TraversalOperations
import io.github.amichne.kast.traversal.contract.TraversalPlan
import io.github.amichne.kast.traversal.contract.TraversalPosition
import io.github.amichne.kast.traversal.contract.TraversalQualification
import io.github.amichne.kast.traversal.contract.TraversalRecord
import io.github.amichne.kast.traversal.contract.TraversalResult
import io.github.amichne.kast.workspace.contract.UnimportedSourceRoots

internal sealed interface QueryWalkStageResult {
    data object NotStarted : QueryWalkStageResult

    data object ContractRejected : QueryWalkStageResult

    data class SourceRootsNotImported(val roots: UnimportedSourceRoots) : QueryWalkStageResult

    data class Read(
        val symbols: List<QuerySymbol>,
        val continuation: TraversalContinuation?,
        val observation: QueryWalkObservation?,
        val occurrences: List<QueryOccurrence> = emptyList(),
        val omissions: List<QueryRelationOmission> = emptyList(),
    ) : QueryWalkStageResult
}

internal fun QueryWalkStageResult.Read.nextTasks(task: PipelineTask.Walk): List<PipelineTask> =
    symbols.map { PipelineTask.Symbol(it, task.stage.next) } +
        occurrences.map(PipelineTask::Occurrence) +
        omissions.map(PipelineTask::Omission) +
        observation?.evidenceUnits().orEmpty().map(PipelineTask::WalkObservation) +
        listOfNotNull(continuation?.let { task.copy(cursor = it) })

/** Query owns scheduling; the traversal domain owns breadth-first expansion and its continuation. */
internal class QueryWalkStage(
    private val traversal: TraversalOperations,
    private val ceiling: TraversalBudget,
) {
    suspend fun read(task: PipelineTask.Walk, state: QueryExecutionState): QueryWalkStageResult {
        val budget =
            state.traversalBudget(state.request.budget.outputResults.value, task.stage.extent, ceiling)
                ?: return QueryWalkStageResult.NotStarted
        val plan =
            if (task.cursor == null) {
                when (
                    val admitted =
                        TraversalPlan.start(
                            task.value.selector,
                            task.stage.meaning,
                            budget,
                            task.stage.strategy,
                            task.stage.expansion,
                            task.stage.dispatch,
                        )
                ) {
                    is Refinement.Refined -> admitted.value
                    is Refinement.Rejected -> return QueryWalkStageResult.ContractRejected
                }
            } else {
                when (
                    val admitted =
                        TraversalPlan.resume(
                            task.value.selector,
                            task.stage.meaning,
                            budget,
                            task.cursor,
                            task.stage.strategy,
                            task.stage.expansion,
                            task.stage.dispatch,
                        )
                ) {
                    is Refinement.Refined -> admitted.value
                    is Refinement.Rejected -> return QueryWalkStageResult.ContractRejected
                }
            }
        return when (val result = traversal.run(plan)) {
            is TraversalResult.OfPlan -> project(result, plan, task, state)
            is TraversalResult.SourceRootsNotImported -> QueryWalkStageResult.SourceRootsNotImported(result.roots)
        }
    }

    private fun project(
        result: TraversalResult.OfPlan,
        plan: TraversalPlan,
        task: PipelineTask.Walk,
        state: QueryExecutionState,
    ): QueryWalkStageResult {
        if (!result.matchesPlan(plan)) return QueryWalkStageResult.ContractRejected
        val omissions =
            when (val admitted = result.terminalOmissions(task)) {
                is Refinement.Refined -> admitted.value
                is Refinement.Rejected -> return QueryWalkStageResult.ContractRejected
            }
        return result.toStageResult(task, state).copy(omissions = omissions).forOccurrenceOutput(task)
    }
}

private fun QueryWalkStageResult.Read.forOccurrenceOutput(task: PipelineTask.Walk): QueryWalkStageResult.Read {
    if ((task.stage.next as? ExactQueryStage.Emit)?.output != QueryOutputSyntax.Occurrences) return this
    val references = observation?.referenceOccurrences.orEmpty().map { it.reference }
    val declarations = symbols.flatMap { symbol ->
        (symbol.walkArrival as? QueryWalkArrival.Proven)
            ?.records
            .orEmpty()
            .filter { record ->
                references.none { it.occurrence == record.fact.occurrence && it.target == record.fact.target }
            }
            .map { QueryOccurrence.Declaration(symbol, it.fact) }
    }
    return copy(symbols = emptyList(), occurrences = references.map(QueryOccurrence::Reference) + declarations)
}

/**
 * A walk that ends on a relation limitation keeps each reason as an omission of the walk's start, so the evidence
 * summary counts it. A resumable page repeats its reasons on the next page, so only the terminal page records them.
 */
private fun TraversalResult.OfPlan.terminalOmissions(
    task: PipelineTask.Walk
): Refinement<List<QueryRelationOmission>, io.github.amichne.kast.query.contract.QueryRelationOmissionFailure> =
    when (this) {
        is TraversalResult.Complete -> Refinement.Refined(emptyList())
        is TraversalResult.Rejected -> Refinement.Refined(emptyList())
        is TraversalResult.Qualified ->
            when (val terminal = qualification) {
                is TraversalQualification.Resumable -> Refinement.Refined(emptyList())
                is TraversalQualification.TerminalIncomplete ->
                    terminal.relationLimitations.sortedBy(RelationLimitation::ordinal).fold(
                        Refinement.Refined(emptyList<QueryRelationOmission>())
                            as
                            Refinement<
                                List<QueryRelationOmission>,
                                io.github.amichne.kast.query.contract.QueryRelationOmissionFailure,
                            >
                    ) { admitted, reason ->
                        when (admitted) {
                            is Refinement.Rejected -> admitted
                            is Refinement.Refined ->
                                when (val omission = task.omission(reason)) {
                                    is Refinement.Refined -> Refinement.Refined(admitted.value + omission.value)
                                    is Refinement.Rejected -> omission
                                }
                        }
                    }
            }
    }

private fun PipelineTask.Walk.omission(reason: RelationLimitation) =
    QueryRelationOmission.create(
        value.selector,
        stage.meaning,
        RelationOmissionEvidence.unmeasured(RelationProviderKind.forMeaning(stage.meaning), reason),
    )

private fun TraversalResult.OfPlan.matchesPlan(requested: TraversalPlan): Boolean =
    when (this) {
        is TraversalResult.Complete -> page.plan.matches(requested)
        is TraversalResult.Qualified -> page.plan.matches(requested)
        is TraversalResult.Rejected -> true
    }

private fun TraversalPlan.matches(requested: TraversalPlan): Boolean =
    start.fingerprint == requested.start.fingerprint &&
        start.lease == requested.start.lease &&
        scope == requested.scope &&
        meaning == requested.meaning &&
        budget == requested.budget &&
        strategy == requested.strategy &&
        dispatch == requested.dispatch &&
        identity == requested.identity &&
        position.matches(requested.position)

private fun TraversalPosition.matches(requested: TraversalPosition): Boolean =
    when (this) {
        TraversalPosition.Start -> requested is TraversalPosition.Start
        is TraversalPosition.Resume ->
            requested is TraversalPosition.Resume && continuation.fingerprint == requested.continuation.fingerprint
    }

private fun TraversalResult.OfPlan.toStageResult(
    task: PipelineTask.Walk,
    state: QueryExecutionState,
): QueryWalkStageResult.Read =
    when (this) {
        is TraversalResult.Complete -> {
            state.consume(page.examinedWorkUnits.value.coerceAtLeast(1L))
            val _ = state.observeTime()
            QueryWalkStageResult.Read(
                page.records.map { it.toQuerySymbol(task.value, state) },
                null,
                QueryWalkObservation.from(this),
            )
        }
        is TraversalResult.Qualified -> {
            state.consume(page.examinedWorkUnits.value.coerceAtLeast(1L))
            state.traversalLimited(qualification)
            val _ = state.observeTime()
            QueryWalkStageResult.Read(
                page.records.map { it.toQuerySymbol(task.value, state) },
                (qualification as? TraversalQualification.Resumable)?.continuation,
                QueryWalkObservation.from(this),
            )
        }
        is TraversalResult.Rejected -> {
            state.failure(QueryItemFailure.Walk(task.value.selector, task.stage.meaning, reason))
            state.limit(QueryLimitation.TRAVERSAL_INCOMPLETE)
            QueryWalkStageResult.Read(emptyList(), null, null)
        }
    }

private fun TraversalRecord.toQuerySymbol(input: QuerySymbol, state: QueryExecutionState): QuerySymbol =
    fact.toQuerySymbol(input.connections, state).let { expanded ->
        expanded.copy(
            arrival = input.arrival.merge(expanded.arrival),
            walkArrival = input.walkArrival.merge(QueryWalkArrival.Proven.one(this)),
        )
    }
