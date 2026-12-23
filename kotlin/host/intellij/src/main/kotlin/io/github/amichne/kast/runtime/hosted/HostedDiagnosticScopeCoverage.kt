package io.github.amichne.kast.runtime.hosted

import io.github.amichne.kast.diagnostic.contract.DiagnosticScopeCoverage
import io.github.amichne.kast.diagnostic.contract.DiagnosticScopeQuery
import io.github.amichne.kast.kernel.Refinement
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
import io.github.amichne.kast.workspace.contract.CanonicalSourceRoot
import java.nio.file.Path

/**
 * Names each unimported root inside a diagnostic scope. Imported files keep their findings, so a check is incomplete
 * here, not rejected. A Java root counts too: Kotlin that uses its new classes reports false errors until the workspace
 * is imported again.
 */
internal class HostedDiagnosticScopeCoverage(private val sourceRoots: SourceRootCoveragePort) :
    DiagnosticScopeCoverage {
    override suspend fun unimportedRoots(query: DiagnosticScopeQuery): List<CanonicalSourceRoot> =
        when (val coverage = sourceRoots.cover(AUTHORED_SOURCES, query.constraints())) {
            SourceRootCoverage.Imported -> emptyList()
            is SourceRootCoverage.NotImported -> coverage.roots.roots.map { it.sourceRoot }.distinct()
        }

    /** The scope's own path; a workspace scope, or a path no restriction can spell, reads every authored root. */
    private fun DiagnosticScopeQuery.constraints(): SymbolDiscoveryConstraints {
        val relative = Path.of(lease.workspaceRoot.value).relativize(path).joinToString("/")
        return when (val directory = SymbolDiscoveryDirectory.parse(relative)) {
            is Refinement.Refined ->
                SymbolDiscoveryConstraints(
                    directory =
                        SymbolDiscoveryDirectoryConstraint(directory.value, SymbolDiscoveryContainment.DESCENDANTS),
                    packageName = null,
                )
            is Refinement.Rejected -> SymbolDiscoveryConstraints.None
        }
    }

    private companion object {
        val AUTHORED_SOURCES =
            SymbolSearchScope.Workspace(
                SymbolSourceKindPolicy.PRODUCTION_AND_TEST,
                SymbolGeneratedSourcePolicy.EXCLUDE,
                SymbolLibraryPolicy.EXCLUDE,
            )
    }
}
