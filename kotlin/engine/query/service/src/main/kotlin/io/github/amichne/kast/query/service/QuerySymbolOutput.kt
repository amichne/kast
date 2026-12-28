package io.github.amichne.kast.query.service

import io.github.amichne.kast.kernel.Refinement
import io.github.amichne.kast.query.contract.ExactQueryStage
import io.github.amichne.kast.query.contract.QueryFactsFailure
import io.github.amichne.kast.query.contract.QueryOutputSyntax
import io.github.amichne.kast.query.contract.QuerySymbol
import io.github.amichne.kast.query.contract.QuerySymbolFacts
import io.github.amichne.kast.query.contract.QuerySymbolField
import io.github.amichne.kast.query.contract.QuerySymbolSource

/** Final symbol projection retains source-read failures and shares the interpreter output authority. */
internal suspend fun QueryReadStages.emitSymbol(
    task: PipelineTask.Symbol,
    stage: ExactQueryStage.Emit,
    state: QueryExecutionState,
    tasks: ArrayDeque<PipelineTask>,
    emit: (Long, () -> Unit) -> Boolean,
    append: (QuerySymbol) -> Unit,
): Boolean {
    val expanded = task.expandOutput(stage.output)
    if (expanded != null) {
        tasks.removeFirst()
        expanded.asReversed().forEach(tasks::addFirst)
        return true
    }
    val output =
        stage.output as? QueryOutputSyntax.Symbols
            ?: run {
                state.contractViolation = true
                return false
            }
    if (QuerySymbolField.FACTS in output.fields.values && task.value.facts is QuerySymbolFacts.Pending)
        return projectFacts(task, state, tasks)
    if (QuerySymbolField.SOURCE !in output.fields.values || task.value.source !is QuerySymbolSource.Pending) {
        val row = task.value.selected(output)
        return emit(row.projectedUtf8Size()) { append(row) }
    }
    val resources =
        when (val admitted = state.sourceResources()) {
            is Refinement.Rejected -> return false
            is Refinement.Refined -> admitted.value
        }
    tasks.removeFirst()
    tasks.addFirst(task.copy(value = sourceWindow(task.value, state, resources)))
    return !state.contractViolation
}

/** Reads the facts for the output. A rejected read keeps its row, and the failure says why the field is absent. */
private suspend fun QueryReadStages.projectFacts(
    task: PipelineTask.Symbol,
    state: QueryExecutionState,
    tasks: ArrayDeque<PipelineTask>,
): Boolean =
    when (val admitted = readFacts(task, state)) {
        is Refinement.Rejected -> false
        is Refinement.Refined -> {
            val read = admitted.value
            when (val facts = read.facts) {
                is QuerySymbolFacts.Rejected -> state.factsFailure(read, QueryFactsFailure.Rejected(facts.reason))
                is QuerySymbolFacts.Returned,
                QuerySymbolFacts.Pending -> Unit
            }
            tasks.removeFirst()
            tasks.addFirst(task.copy(value = read))
            !state.contractViolation
        }
    }

/** Facts that only a predicate used do not take space in the page or in the retained result. */
private fun QuerySymbol.selected(output: QueryOutputSyntax.Symbols): QuerySymbol =
    if (QuerySymbolField.FACTS in output.fields.values) this else copy(facts = QuerySymbolFacts.Pending)
