package io.github.amichne.kast.diagnostic.service

import io.github.amichne.kast.diagnostic.contract.DiagnosticScanResult
import io.github.amichne.kast.diagnostic.contract.DiagnosticScopeCoverage
import io.github.amichne.kast.diagnostic.contract.DiagnosticScopeQuery
import io.github.amichne.kast.diagnostic.contract.DiagnosticSourceCoverage

/** Source can reach an unimported root between pages, so the last page asks again before it claims completion. */
internal suspend fun DiagnosticScopeCoverage.settled(
    query: DiagnosticScopeQuery,
    result: DiagnosticScanResult,
): DiagnosticScanResult =
    when (result) {
        is DiagnosticScanResult.Complete ->
            when (val coverage = cover(query)) {
                is DiagnosticSourceCoverage.Imported -> result.copy(imported = coverage.proof)
                is DiagnosticSourceCoverage.NotImported ->
                    DiagnosticScanResult.Qualified(result.page.copy(unimportedRoots = coverage.roots))
            }
        is DiagnosticScanResult.Advancing,
        is DiagnosticScanResult.Qualified,
        is DiagnosticScanResult.Rejected -> result
    }
