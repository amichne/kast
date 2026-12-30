package io.github.amichne.kast.diagnostic.intellij.inspection

import io.github.amichne.kast.diagnostic.contract.DiagnosticEnumerationFailure
import io.github.amichne.kast.diagnostic.contract.DiagnosticEnumerationRequest
import io.github.amichne.kast.diagnostic.contract.DiagnosticEnumerationResult
import io.github.amichne.kast.diagnostic.contract.DiagnosticScopeEnumerator
import io.github.amichne.kast.diagnostic.contract.DiagnosticScopeQuery
import io.github.amichne.kast.diagnostic.contract.DiagnosticScopeResolutionFailure
import io.github.amichne.kast.diagnostic.intellij.diagnosticScopeBudget
import io.github.amichne.kast.kernel.ReadLimits
import io.github.amichne.kast.kernel.Refinement
import io.github.amichne.kast.protocol.contract.InspectionReadFailure
import io.github.amichne.kast.protocol.contract.InspectionRunRejection
import io.github.amichne.kast.protocol.contract.InspectionScopeProblem
import java.nio.file.Path

/**
 * Every authored Kotlin file that [query] selects, in path order. One page of the index never ends the search, so a
 * file is absent only when the index does not have it. [workspace] gives the paths their file system.
 */
suspend fun DiagnosticScopeEnumerator.kotlinFiles(
    query: DiagnosticScopeQuery,
    limits: ReadLimits,
    workspace: Path,
): Refinement<List<Path>, InspectionRunRejection> {
    val files = mutableSetOf<Path>()
    var request: DiagnosticEnumerationRequest = DiagnosticEnumerationRequest.First(query)
    while (true) {
        val page = enumerate(request, diagnosticScopeBudget(limits))
        files += page.files.map { workspace.resolve(it.value) }
        when (page) {
            is DiagnosticEnumerationResult.Advancing -> request = DiagnosticEnumerationRequest.Resume(page.cursor)
            is DiagnosticEnumerationResult.Exhausted ->
                return if (files.isEmpty()) scope(InspectionScopeProblem.NO_KOTLIN_SOURCE)
                else Refinement.Refined(files.sorted())
            is DiagnosticEnumerationResult.Rejected -> return page.failure.inspectionRejection()
        }
    }
}

private fun DiagnosticEnumerationFailure.inspectionRejection(): Refinement.Rejected<InspectionRunRejection> =
    when (this) {
        is DiagnosticEnumerationFailure.Scope -> reason.inspectionRejection()
        is DiagnosticEnumerationFailure.IncreaseGrant,
        DiagnosticEnumerationFailure.RetentionCapacity,
        DiagnosticEnumerationFailure.IndexModeUnsupported -> read(InspectionReadFailure.SCOPE_UNAVAILABLE)
    }

fun DiagnosticScopeResolutionFailure.inspectionRejection(): Refinement.Rejected<InspectionRunRejection> =
    when (this) {
        DiagnosticScopeResolutionFailure.INVALID_SCOPE -> scope(InspectionScopeProblem.INVALID)
        DiagnosticScopeResolutionFailure.EMPTY -> scope(InspectionScopeProblem.NO_KOTLIN_SOURCE)
        DiagnosticScopeResolutionFailure.ABSENT -> scope(InspectionScopeProblem.ABSENT)
        DiagnosticScopeResolutionFailure.LIMIT_EXCEEDED,
        DiagnosticScopeResolutionFailure.UNAVAILABLE -> read(InspectionReadFailure.SCOPE_UNAVAILABLE)
        DiagnosticScopeResolutionFailure.WORKSPACE_NOT_READY -> read(InspectionReadFailure.WORKSPACE_NOT_READY)
    }

private fun scope(problem: InspectionScopeProblem): Refinement.Rejected<InspectionRunRejection> =
    Refinement.Rejected(InspectionRunRejection.Scope(problem))

private fun read(reason: InspectionReadFailure): Refinement.Rejected<InspectionRunRejection> =
    Refinement.Rejected(InspectionRunRejection.Read(reason))
