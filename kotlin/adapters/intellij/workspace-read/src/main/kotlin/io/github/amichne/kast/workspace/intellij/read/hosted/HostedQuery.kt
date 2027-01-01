package io.github.amichne.kast.workspace.intellij.read.hosted

sealed interface HostedQueryResult {
    data class Rejected(
        val failure: HostedQueryFailure,
        val stage: HostedQueryStage = HostedQueryStage.REQUEST_ADMISSION,
        val executionBudget: io.github.amichne.kast.protocol.contract.ExecutionBudgetPresence =
            io.github.amichne.kast.protocol.contract.ExecutionBudgetPresence.Absent,
    ) : HostedQueryResult
}

internal sealed interface HostedSemanticRead<out Evidence> {
    data class Resolved<Evidence>(val evidence: Evidence) : HostedSemanticRead<Evidence>

    data class Rejected(val failure: HostedQueryFailure) : HostedSemanticRead<Nothing>
}
