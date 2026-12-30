package io.github.amichne.kast.runtime.hosted

import io.github.amichne.kast.kernel.ExecutionAllowance
import io.github.amichne.kast.kernel.Refinement
import io.github.amichne.kast.kernel.RequestedExecutionBudget
import io.github.amichne.kast.kernel.ResultLimit
import io.github.amichne.kast.kernel.ReturnedByteLimit
import io.github.amichne.kast.protocol.contract.MAX_PROTOCOL_ITEMS
import io.github.amichne.kast.protocol.contract.requestedExecutionBudget
import io.github.amichne.kast.workspace.intellij.read.hosted.HostedBudgetProfile
import io.github.amichne.kast.workspace.intellij.read.hosted.HostedExecutionBudgetRequest

internal fun HostedRequest.Read.executionBudget(): HostedExecutionBudgetRequest =
    HostedExecutionBudgetRequest(
        requested =
            when (this) {
                is HostedRequest.Query ->
                    when (val query = request) {
                        is io.github.amichne.kast.protocol.contract.QueryRunRequest.Run ->
                            query.requestedExecutionBudget()
                        is io.github.amichne.kast.protocol.contract.QueryRunRequest.Resume,
                        is io.github.amichne.kast.protocol.contract.QueryRunRequest.ReadResult ->
                            query.executionBudget?.requested() ?: RequestedExecutionBudget()
                    }
                is HostedRequest.Source -> request.executionBudget?.requested() ?: RequestedExecutionBudget()
                is HostedRequest.Diagnostic -> request.executionBudget?.requested() ?: RequestedExecutionBudget()
                is HostedRequest.DeclaredEffectsCheck -> RequestedExecutionBudget()
                is HostedRequest.PlanCallReplacement,
                is HostedRequest.Inspect -> wholeSelection
            },
        profile =
            when (this) {
                is HostedRequest.Source -> HostedBudgetProfile.SOURCE
                else -> HostedBudgetProfile.SEMANTIC
            },
        maximumResults = maximumAnswerItems,
    )

private val maximumAnswerItems: ResultLimit = ResultLimit.parse(MAX_PROTOCOL_ITEMS).authoredLimit()

/** A cleanup reads as an inspection does, although its request is a change. */
internal val wholeSelectionBudget: HostedExecutionBudgetRequest
    get() =
        HostedExecutionBudgetRequest(
            requested = wholeSelection,
            profile = HostedBudgetProfile.SEMANTIC,
            maximumResults = maximumAnswerItems,
        )

/**
 * A plan needs each use of a function and an inspection needs each file, so a partial selection is worth nothing. The
 * Host still limits the results and the bytes to what one answer can hold, and the caller limits the time.
 */
private val wholeSelection =
    RequestedExecutionBudget.RunnerControlled(
        results = ExecutionAllowance.Requested(maximumAnswerItems),
        returnedBytes = ExecutionAllowance.Requested(ReturnedByteLimit.parse(Long.MAX_VALUE).authoredLimit()),
    )

private fun <Limit> Refinement<Limit, *>.authoredLimit(): Limit =
    when (this) {
        is Refinement.Refined -> value
        is Refinement.Rejected -> error("An authored limit is out of range: $failure")
    }
