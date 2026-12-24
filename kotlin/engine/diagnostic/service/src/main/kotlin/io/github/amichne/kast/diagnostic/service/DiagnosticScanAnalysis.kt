package io.github.amichne.kast.diagnostic.service

import io.github.amichne.kast.diagnostic.contract.DiagnosticCheckResult
import io.github.amichne.kast.diagnostic.contract.DiagnosticFact
import io.github.amichne.kast.diagnostic.contract.DiagnosticLimitation
import io.github.amichne.kast.diagnostic.contract.DiagnosticReadRejection
import io.github.amichne.kast.diagnostic.contract.DiagnosticSourceFile
import io.github.amichne.kast.kernel.Refinement

/** What one compiler check adds to a scan. It claims no completion: the scan decides that from its own coverage. */
internal data class DiagnosticScanAnalysis(
    val facts: List<DiagnosticFact>,
    val files: List<DiagnosticSourceFile>,
    val limitations: Set<DiagnosticLimitation>,
)

/** A check over unimported source keeps its findings here. The scan then names the roots, so it cannot end complete. */
internal fun DiagnosticCheckResult.analyzed(): Refinement<DiagnosticScanAnalysis, DiagnosticReadRejection> =
    when (this) {
        is DiagnosticCheckResult.Complete ->
            Refinement.Refined(DiagnosticScanAnalysis(batch.facts, coverage.analyzedFiles, emptySet()))
        is DiagnosticCheckResult.Qualified ->
            Refinement.Refined(DiagnosticScanAnalysis(batch.facts, coverage.analyzedFiles, coverage.limitations))
        is DiagnosticCheckResult.SourceRootsNotImported ->
            Refinement.Refined(DiagnosticScanAnalysis(batch.facts, analyzedFiles, limitations))
        is DiagnosticCheckResult.Rejected -> Refinement.Rejected(reason)
    }
