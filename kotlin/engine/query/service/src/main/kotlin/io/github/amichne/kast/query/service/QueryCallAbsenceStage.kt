package io.github.amichne.kast.query.service

import io.github.amichne.kast.kernel.Refinement
import io.github.amichne.kast.query.contract.QueryBranchOutcome
import io.github.amichne.kast.query.contract.QueryCallAbsenceFailure
import io.github.amichne.kast.query.contract.QueryItemFailure
import io.github.amichne.kast.query.contract.QueryRelationOmission
import io.github.amichne.kast.relation.contract.RelationAcceptedCompleteness
import io.github.amichne.kast.relation.contract.RelationBatch
import io.github.amichne.kast.relation.contract.RelationBudget
import io.github.amichne.kast.relation.contract.RelationContinuation
import io.github.amichne.kast.relation.contract.RelationIncompleteCoverage
import io.github.amichne.kast.relation.contract.RelationLimitation
import io.github.amichne.kast.relation.contract.RelationMeaning
import io.github.amichne.kast.relation.contract.RelationOperations
import io.github.amichne.kast.relation.contract.RelationReadResult
import io.github.amichne.kast.relation.contract.RelationReferenceContext
import io.github.amichne.kast.relation.contract.RelationReferenceOccurrence
import io.github.amichne.kast.relation.contract.RelationReferenceUsage
import io.github.amichne.kast.symbol.contract.DirectCallGap
import io.github.amichne.kast.symbol.contract.DirectCallSearch
import io.github.amichne.kast.workspace.contract.UnimportedSourceRoots

/** What the pages of one search left open while none of them had a call. */
internal data class QueryCallAbsenceDoubt(
    val omissions: List<QueryRelationOmission>,
    val failures: Set<QueryCallAbsenceFailure>,
) {
    operator fun plus(later: QueryCallAbsenceDoubt): QueryCallAbsenceDoubt =
        QueryCallAbsenceDoubt((omissions + later.omissions).distinct(), failures + later.failures)

    companion object {
        val None = QueryCallAbsenceDoubt(emptyList(), emptySet())
    }
}

internal sealed interface QueryCallAbsenceResult {
    data object NotStarted : QueryCallAbsenceResult

    data object ContractRejected : QueryCallAbsenceResult

    data class SourceRootsNotImported(val roots: UnimportedSourceRoots) : QueryCallAbsenceResult

    sealed interface Read : QueryCallAbsenceResult

    /** One confirmed call decides, whatever the rest of the search would find. */
    data object Called : Read

    /** The search is complete, and it found no call. */
    data object NotCalled : Read

    /** No call so far. The next page can still have one. */
    data class Open(val cursor: RelationContinuation, val doubt: QueryCallAbsenceDoubt) : Read

    /** The search ended without a call, and [omissions] and the recorded failures say why it proves nothing. */
    data class Undecided(val omissions: List<QueryRelationOmission>) : Read
}

internal fun QueryCallAbsenceResult.Read.nextTasks(task: PipelineTask.CallAbsence): List<PipelineTask> =
    when (this) {
        QueryCallAbsenceResult.Called -> emptyList()
        QueryCallAbsenceResult.NotCalled -> listOf(PipelineTask.Symbol(task.value, task.next))
        is QueryCallAbsenceResult.Open -> listOf(task.copy(cursor = cursor, doubt = doubt))
        is QueryCallAbsenceResult.Undecided -> omissions.map(PipelineTask::Omission)
    }

/**
 * Decides if a function has a call in one source domain.
 *
 * The search reads references, not callers: a reference names the called function wherever the call is, also in a
 * lambda whose invoker is unknown and in a property initializer.
 */
internal class QueryCallAbsenceStage(private val relations: RelationOperations) {
    suspend fun read(task: PipelineTask.CallAbsence, state: QueryExecutionState): QueryCallAbsenceResult =
        when (val search = DirectCallSearch.of(task.value.selector)) {
            DirectCallSearch.FindsEachCall -> search(task, state, QueryCallAbsenceDoubt.None)
            is DirectCallSearch.CanMissCalls -> {
                val doubt = QueryCallAbsenceDoubt(emptyList(), setOf(QueryCallAbsenceFailure.CanMissCalls(search.gap)))
                when (search.gap) {
                    DirectCallGap.NOT_A_FUNCTION -> task.undecided(doubt, emptySet(), state)
                    DirectCallGap.MAPPED_TYPE,
                    DirectCallGap.CONSTRUCTOR,
                    DirectCallGap.STRING_CONVERSION,
                    DirectCallGap.EQUALITY -> search(task, state, doubt)
                }
            }
        }

    /** A partial search can still confirm a call, so a query that needs a complete answer reads on past a gap. */
    private suspend fun search(
        task: PipelineTask.CallAbsence,
        state: QueryExecutionState,
        gap: QueryCallAbsenceDoubt,
    ): QueryCallAbsenceResult =
        when (val budget = state.relationBudget(state.request.budget.outputResults.value)) {
            null -> QueryCallAbsenceResult.NotStarted
            else -> searchPage(task = task, state = state, gap = gap, budget = budget)
        }

    private suspend fun searchPage(
        task: PipelineTask.CallAbsence,
        state: QueryExecutionState,
        gap: QueryCallAbsenceDoubt,
        budget: RelationBudget,
    ): QueryCallAbsenceResult {
        val request =
            when (
                val admitted =
                    relationRequest(
                        subject = task.value.selector,
                        meaning = RelationMeaning.References,
                        expansion = task.callers,
                        cursor = task.cursor,
                        budget = budget,
                    )
            ) {
                is Refinement.Refined -> admitted.value.accepting(RelationAcceptedCompleteness.PARTIAL)
                is Refinement.Rejected -> return QueryCallAbsenceResult.ContractRejected
            }
        return state.branches.read(request.meaning.queryBranch(), request.subject, request.boundary) { receipt ->
            when (val result = relations.read(request)) {
                is RelationReadResult.OfSubject -> {
                    receipt.relationResult(result)
                    decide(result, task, state, gap)
                }
                is RelationReadResult.SourceRootsNotImported -> {
                    receipt.returned(QueryBranchOutcome.REJECTED, 0)
                    QueryCallAbsenceResult.SourceRootsNotImported(result.roots)
                }
            }
        }
    }

    private fun decide(
        result: RelationReadResult.OfSubject,
        task: PipelineTask.CallAbsence,
        state: QueryExecutionState,
        gap: QueryCallAbsenceDoubt,
    ): QueryCallAbsenceResult {
        val omissions =
            when (val admitted = result.queryOmissions(task.value.selector, RelationMeaning.References)) {
                is Refinement.Refined -> admitted.value
                is Refinement.Rejected -> return QueryCallAbsenceResult.ContractRejected
            }
        return when (result) {
            is RelationReadResult.Complete -> {
                val doubt = task.doubt + gap + result.batch.doubt(omissions)
                state.consume(result.batch.examinedWorkUnits.value.coerceAtLeast(1L))
                when {
                    result.batch.hasCall() -> QueryCallAbsenceResult.Called
                    doubt == QueryCallAbsenceDoubt.None -> QueryCallAbsenceResult.NotCalled
                    else -> task.undecided(doubt, emptySet(), state)
                }
            }
            is RelationReadResult.Qualified -> {
                val doubt = task.doubt + gap + result.batch.doubt(omissions)
                state.consume(result.batch.examinedWorkUnits.value.coerceAtLeast(1L))
                if (result.batch.hasCall()) QueryCallAbsenceResult.Called
                else
                    when (val coverage = result.coverage) {
                        is RelationIncompleteCoverage.Resumable ->
                            QueryCallAbsenceResult.Open(coverage.continuation, doubt)
                        is RelationIncompleteCoverage.TerminalIncomplete ->
                            task.undecided(doubt, coverage.limitations, state)
                        is RelationIncompleteCoverage.Refused -> task.undecided(doubt, coverage.limitations, state)
                    }
            }
            is RelationReadResult.Rejected -> {
                state.failure(QueryItemFailure.Relation(task.value.selector, RelationMeaning.References, result.reason))
                task.undecided(task.doubt, emptySet(), state)
            }
        }
    }
}

/** The row leaves the answer, so the answer is not complete, and its evidence names each cause. */
private fun PipelineTask.CallAbsence.undecided(
    doubt: QueryCallAbsenceDoubt,
    limitations: Set<RelationLimitation>,
    state: QueryExecutionState,
): QueryCallAbsenceResult {
    doubt.failures.forEach { state.failure(QueryItemFailure.CallAbsence(value.selector, it)) }
    state.relationTerminallyLimited(limitations)
    return QueryCallAbsenceResult.Undecided(doubt.omissions)
}

private fun RelationBatch.hasCall(): Boolean = referenceOccurrences.any { it.usage == RelationReferenceUsage.CALL }

private fun RelationBatch.doubt(omissions: List<QueryRelationOmission>): QueryCallAbsenceDoubt =
    QueryCallAbsenceDoubt(
        omissions,
        if (referenceOccurrences.any { it.canBeCall() }) setOf(QueryCallAbsenceFailure.UnclassifiedReference)
        else emptySet(),
    )

private fun RelationReferenceOccurrence.canBeCall(): Boolean =
    when (usage) {
        RelationReferenceUsage.CALL -> true
        RelationReferenceUsage.FUNCTION_VALUE,
        RelationReferenceUsage.DOCUMENTATION -> false
        RelationReferenceUsage.MENTION ->
            when (context) {
                RelationReferenceContext.IMPORT,
                RelationReferenceContext.ALIASED_IMPORT,
                RelationReferenceContext.LABEL -> false
                RelationReferenceContext.CODE,
                RelationReferenceContext.TYPE,
                RelationReferenceContext.CALLABLE_REFERENCE,
                RelationReferenceContext.COMPANION,
                RelationReferenceContext.FILE_ANNOTATION -> true
            }
    }
