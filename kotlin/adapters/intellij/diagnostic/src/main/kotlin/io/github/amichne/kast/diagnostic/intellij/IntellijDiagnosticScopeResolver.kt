package io.github.amichne.kast.diagnostic.intellij

import io.github.amichne.kast.diagnostic.contract.DiagnosticScopeResolutionFailure
import io.github.amichne.kast.kernel.ElapsedTimeLimitMillis
import io.github.amichne.kast.kernel.ReadLimitParameter
import io.github.amichne.kast.kernel.ReadLimits
import io.github.amichne.kast.kernel.Refinement
import io.github.amichne.kast.kernel.ResourceBudget
import io.github.amichne.kast.kernel.ResultLimit
import io.github.amichne.kast.kernel.WorkUnitLimit
import io.github.amichne.kast.workspace.intellij.read.ProjectSourceFileFailure

internal fun ProjectSourceFileFailure.diagnosticFailure(): DiagnosticScopeResolutionFailure =
    when (this) {
        ProjectSourceFileFailure.INVALID_SCOPE -> DiagnosticScopeResolutionFailure.INVALID_SCOPE
        ProjectSourceFileFailure.ABSENT -> DiagnosticScopeResolutionFailure.ABSENT
        ProjectSourceFileFailure.UNAVAILABLE -> DiagnosticScopeResolutionFailure.UNAVAILABLE
        ProjectSourceFileFailure.LIMIT_EXCEEDED -> DiagnosticScopeResolutionFailure.LIMIT_EXCEEDED
    }

internal fun diagnosticScopeBudget(limits: ReadLimits) =
    ResourceBudget(
        resultLimit = ResultLimit.parse(limits[ReadLimitParameter.DIAGNOSTIC_SCOPE_FILES].value).constant(),
        workUnitLimit = WorkUnitLimit.parse(limits[ReadLimitParameter.DIAGNOSTIC_SCOPE_WORK].value.toLong()).constant(),
        elapsedTimeLimit =
            ElapsedTimeLimitMillis.parse(limits[ReadLimitParameter.DIAGNOSTIC_SCOPE_MILLIS].value.toLong()).constant(),
    )

private fun <Value, Failure> Refinement<Value, Failure>.constant(): Value =
    when (this) {
        is Refinement.Refined -> value
        is Refinement.Rejected -> error("Invalid diagnostic scope budget: $failure")
    }
