package io.github.amichne.kast.coordinator.query

import io.github.amichne.kast.kernel.ElapsedTimeLimitMillis
import io.github.amichne.kast.kernel.ResultLimit
import io.github.amichne.kast.kernel.ReturnedByteLimit
import io.github.amichne.kast.kernel.WorkUnitLimit
import io.github.amichne.kast.protocol.contract.ExecutionBudgetDocument

internal fun PublicToolExecutionBudget.lower(): ExecutionBudgetDocument =
    ExecutionBudgetDocument(
        maxElapsedMillis = maxElapsedMs?.let { proven(ElapsedTimeLimitMillis.parse(it)) },
        maxWorkUnits = maxWorkUnits?.let { proven(WorkUnitLimit.parse(it)) },
        maxResults = maxResults?.let { proven(ResultLimit.parse(it)) },
        maxReturnedBytes = maxReturnedBytes?.let { proven(ReturnedByteLimit.parse(it)) },
    )

/** A run has no work allowance: only its timeout and its output page are the caller's to set. */
internal fun PublicToolRunExecutionBudget.lower(): ExecutionBudgetDocument =
    ExecutionBudgetDocument(
        maxElapsedMillis = maxElapsedMs?.let { proven(ElapsedTimeLimitMillis.parse(it)) },
        maxResults = maxResults?.let { proven(ResultLimit.parse(it)) },
        maxReturnedBytes = maxReturnedBytes?.let { proven(ReturnedByteLimit.parse(it)) },
    )
