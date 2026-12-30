package io.github.amichne.kast.query.service

import io.github.amichne.kast.kernel.Refinement
import io.github.amichne.kast.query.contract.ExactQueryStage
import io.github.amichne.kast.query.contract.QueryLimitation
import io.github.amichne.kast.query.contract.QuerySymbol
import io.github.amichne.kast.query.contract.QuerySymbolFacts

/** The existing predicate task retains resource admission and ordered stage expansion. */
internal suspend fun QueryReadStages.where(
    task: PipelineTask.Symbol,
    stage: ExactQueryStage.Where,
    state: QueryExecutionState,
    tasks: ArrayDeque<PipelineTask>,
): Boolean =
    when (val predicate = stage.predicate) {
        is io.github.amichne.kast.query.contract.QueryPredicate.Primitive -> {
            tasks.removeFirst()
            if (matchesPrimitive(task.value, predicate)) tasks.addFirst(task.copy(stage = stage.next))
            true
        }
        is io.github.amichne.kast.query.contract.QueryPredicate.NotCalledIn -> {
            tasks.removeFirst()
            tasks.addFirst(PipelineTask.CallAbsence(task.value, predicate.callers, stage.next))
            true
        }
        is io.github.amichne.kast.query.contract.QueryPredicate.Visibility ->
            when (val admitted = state.sourceResources()) {
                is Refinement.Rejected -> false
                is Refinement.Refined -> {
                    val values = whereVisibility(task.value, predicate, state, admitted.value)
                    tasks.removeFirst()
                    values.asReversed().forEach { tasks.addFirst(PipelineTask.Symbol(it, stage.next)) }
                    true
                }
            }
        is io.github.amichne.kast.query.contract.QueryFactPredicate ->
            when (val read = readFacts(task, state)) {
                is Refinement.Rejected -> false
                is Refinement.Refined -> {
                    tasks.removeFirst()
                    facts.where(read.value, predicate, state).forEach {
                        tasks.addFirst(PipelineTask.Symbol(it, stage.next))
                    }
                    true
                }
            }
    }

/** One native read for each row, whatever number of predicates and fields use the facts. */
internal suspend fun QueryReadStages.readFacts(
    task: PipelineTask.Symbol,
    state: QueryExecutionState,
): Refinement<QuerySymbol, QueryLimitation> =
    when (task.value.facts) {
        is QuerySymbolFacts.Returned,
        is QuerySymbolFacts.Rejected -> Refinement.Refined(task.value)
        QuerySymbolFacts.Pending ->
            when (val admitted = state.sourceResources()) {
                is Refinement.Rejected -> admitted
                is Refinement.Refined -> Refinement.Refined(facts.read(task.value)).also { state.recordTimeLimit() }
            }
    }
