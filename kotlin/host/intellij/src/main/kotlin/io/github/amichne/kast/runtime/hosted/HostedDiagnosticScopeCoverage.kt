package io.github.amichne.kast.runtime.hosted

import io.github.amichne.kast.diagnostic.contract.DiagnosticScopeCoverage
import io.github.amichne.kast.diagnostic.contract.DiagnosticSourceCoverage
import io.github.amichne.kast.symbol.contract.EvidenceSources
import io.github.amichne.kast.symbol.contract.SourceRootCoverage
import io.github.amichne.kast.symbol.contract.SourceRootCoveragePort

/**
 * Names each unimported root of the workspace. A check keeps the findings of imported files, so it is incomplete here,
 * not rejected; an edit is rejected. A Java root counts too: Kotlin that uses its new classes reports false errors
 * until the workspace is imported again.
 */
internal class HostedDiagnosticScopeCoverage(private val sourceRoots: SourceRootCoveragePort) :
    DiagnosticScopeCoverage {
    override suspend fun cover(): DiagnosticSourceCoverage =
        when (val coverage = sourceRoots.cover(EvidenceSources.WORKSPACE)) {
            is SourceRootCoverage.Imported -> DiagnosticSourceCoverage.Imported(coverage.proof)
            is SourceRootCoverage.NotImported -> DiagnosticSourceCoverage.NotImported(coverage.roots)
        }
}
