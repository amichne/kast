package io.github.amichne.kast.runtime.hosted

import io.github.amichne.kast.diagnostic.contract.DiagnosticScopeCoverage
import io.github.amichne.kast.diagnostic.contract.DiagnosticScopeQuery
import io.github.amichne.kast.diagnostic.contract.DiagnosticSourceCoverage
import io.github.amichne.kast.kernel.Refinement
import io.github.amichne.kast.symbol.contract.EvidenceSources
import io.github.amichne.kast.symbol.contract.SourceRootCoverage
import io.github.amichne.kast.symbol.contract.SourceRootCoveragePort
import io.github.amichne.kast.symbol.contract.SymbolDiscoveryConstraints
import io.github.amichne.kast.symbol.contract.SymbolDiscoveryContainment
import io.github.amichne.kast.symbol.contract.SymbolDiscoveryDirectory
import io.github.amichne.kast.symbol.contract.SymbolDiscoveryDirectoryConstraint
import io.github.amichne.kast.symbol.contract.SymbolGeneratedSourcePolicy
import io.github.amichne.kast.symbol.contract.SymbolLibraryPolicy
import io.github.amichne.kast.symbol.contract.SymbolSearchScope
import io.github.amichne.kast.symbol.contract.SymbolSourceKindPolicy
import java.nio.file.Path

/**
 * Names each unimported root inside a diagnostic scope. Imported files keep their findings, so a check is incomplete
 * here, not rejected. A Java root counts too: Kotlin that uses its new classes reports false errors until the workspace
 * is imported again.
 */
internal class HostedDiagnosticScopeCoverage(private val sourceRoots: SourceRootCoveragePort) :
    DiagnosticScopeCoverage {
    override suspend fun cover(query: DiagnosticScopeQuery): DiagnosticSourceCoverage =
        when (val coverage = sourceRoots.cover(query.evidenceSources())) {
            is SourceRootCoverage.Imported -> DiagnosticSourceCoverage.Imported(coverage.proof)
            is SourceRootCoverage.NotImported ->
                DiagnosticSourceCoverage.NotImported(coverage.roots.roots.map { it.sourceRoot }.distinct())
        }
}

/**
 * A diagnostic scan answers which findings the files under one path have, and an empty answer states that they have
 * none. Its completeness rests on the authored source under the scope's own path. A workspace scope, or a path that no
 * restriction can spell, reads every authored root.
 */
internal fun DiagnosticScopeQuery.evidenceSources(): EvidenceSources {
    val relative = Path.of(lease.workspaceRoot.value).relativize(path).joinToString("/")
    return EvidenceSources(
        AUTHORED_SOURCES,
        when (val directory = SymbolDiscoveryDirectory.parse(relative)) {
            is Refinement.Refined ->
                SymbolDiscoveryConstraints(
                    directory =
                        SymbolDiscoveryDirectoryConstraint(directory.value, SymbolDiscoveryContainment.DESCENDANTS),
                    packageName = null,
                )
            is Refinement.Rejected -> SymbolDiscoveryConstraints.None
        },
    )
}

private val AUTHORED_SOURCES =
    SymbolSearchScope.Workspace(
        SymbolSourceKindPolicy.PRODUCTION_AND_TEST,
        SymbolGeneratedSourcePolicy.EXCLUDE,
        SymbolLibraryPolicy.EXCLUDE,
    )
