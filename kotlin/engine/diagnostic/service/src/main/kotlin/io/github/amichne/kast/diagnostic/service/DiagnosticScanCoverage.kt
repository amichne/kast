package io.github.amichne.kast.diagnostic.service

import io.github.amichne.kast.diagnostic.contract.DiagnosticScanResult
import io.github.amichne.kast.diagnostic.contract.DiagnosticScopeCoverage
import io.github.amichne.kast.diagnostic.contract.DiagnosticScopeQuery

/** Source can reach an unimported root between pages, so the last page asks again before it claims completion. */
internal suspend fun DiagnosticScopeCoverage.settled(
    query: DiagnosticScopeQuery,
    result: DiagnosticScanResult,
): DiagnosticScanResult =
    when (result) {
        is DiagnosticScanResult.Complete -> {
            val unimported = unimportedRoots(query)
            if (unimported.isEmpty()) result
            else DiagnosticScanResult.Qualified(result.page.copy(unimportedRoots = unimported))
        }
        is DiagnosticScanResult.Advancing,
        is DiagnosticScanResult.Qualified,
        is DiagnosticScanResult.Rejected -> result
    }
