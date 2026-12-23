package io.github.amichne.kast.symbol.contract

import io.github.amichne.kast.workspace.contract.UnimportedSourceRoots

/** Whether the imported IDE model indexes every owned source root that holds source inside one search scope. */
sealed interface SourceRootCoverage {
    /** No owned root in the scope holds source that the indexes leave out. */
    data object Imported : SourceRootCoverage

    /**
     * Owned roots in the scope hold source that no index covers, so any answer over the scope could omit it. Only a new
     * workspace import clears this; [roots] names each one.
     */
    data class NotImported(val roots: UnimportedSourceRoots) : SourceRootCoverage
}

/**
 * Source-root coverage of one admitted read authority. A reader that enumerates a scope asks before it enumerates,
 * because a scope that is not covered can prove neither a complete answer nor an absence.
 */
fun interface SourceRootCoveragePort {
    suspend fun cover(scope: SymbolSearchScope, constraints: SymbolDiscoveryConstraints): SourceRootCoverage
}
