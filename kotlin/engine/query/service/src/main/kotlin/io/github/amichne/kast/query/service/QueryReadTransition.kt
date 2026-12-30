package io.github.amichne.kast.query.service

import io.github.amichne.kast.workspace.contract.UnimportedSourceRoots

/** What one read of a walk or of a call search does to the pipeline. */
internal sealed interface QueryReadTransition {
    data object NotStarted : QueryReadTransition

    data object ContractRejected : QueryReadTransition

    data class SourceRootsNotImported(val roots: UnimportedSourceRoots) : QueryReadTransition

    /** [tasks] take the place of the task that was read. */
    data class Replaced(val tasks: List<PipelineTask>) : QueryReadTransition
}

internal fun QueryWalkStageResult.transition(task: PipelineTask.Walk): QueryReadTransition =
    when (this) {
        QueryWalkStageResult.NotStarted -> QueryReadTransition.NotStarted
        QueryWalkStageResult.ContractRejected -> QueryReadTransition.ContractRejected
        is QueryWalkStageResult.SourceRootsNotImported -> QueryReadTransition.SourceRootsNotImported(roots)
        is QueryWalkStageResult.Read -> QueryReadTransition.Replaced(nextTasks(task))
    }

internal fun QueryCallAbsenceResult.transition(task: PipelineTask.CallAbsence): QueryReadTransition =
    when (this) {
        QueryCallAbsenceResult.NotStarted -> QueryReadTransition.NotStarted
        QueryCallAbsenceResult.ContractRejected -> QueryReadTransition.ContractRejected
        is QueryCallAbsenceResult.SourceRootsNotImported -> QueryReadTransition.SourceRootsNotImported(roots)
        is QueryCallAbsenceResult.Read -> QueryReadTransition.Replaced(nextTasks(task))
    }

/** [next] runs in its order before the tasks that wait. */
internal fun ArrayDeque<PipelineTask>.replaceFirst(next: List<PipelineTask>) {
    removeFirst()
    next.asReversed().forEach(::addFirst)
}
