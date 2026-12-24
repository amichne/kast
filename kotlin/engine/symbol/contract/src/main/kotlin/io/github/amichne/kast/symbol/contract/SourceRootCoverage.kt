package io.github.amichne.kast.symbol.contract

import io.github.amichne.kast.workspace.contract.ImportedSourceRoots
import io.github.amichne.kast.workspace.contract.UnimportedSourceRoots

/**
 * The sources that the completeness of one read rests on. Each owned root there must be imported. Each read kind states
 * its own in one total function named `evidenceSources`.
 */
data class EvidenceSources(val scope: SymbolSearchScope, val constraints: SymbolDiscoveryConstraints) {
    companion object {
        /** Each owned source root of the workspace, for a read that a declaration in any of them can decide. */
        val WORKSPACE: EvidenceSources =
            EvidenceSources(
                SymbolSearchScope.Workspace(
                    SymbolSourceKindPolicy.PRODUCTION_AND_TEST,
                    SymbolGeneratedSourcePolicy.INCLUDE,
                    SymbolLibraryPolicy.EXCLUDE,
                ),
                SymbolDiscoveryConstraints.None,
            )
    }
}

/** Whether the imported IDE model indexes every owned source root that holds source among some [EvidenceSources]. */
sealed interface SourceRootCoverage {
    /**
     * No owned root among the sources holds source that the indexes leave out; [proof] is the evidence of the check.
     */
    data class Imported(val proof: ImportedSourceRoots) : SourceRootCoverage

    /**
     * Owned roots among the sources hold source that no index covers, so any answer over them could omit it. Only a new
     * workspace import clears this; [roots] names each one.
     */
    data class NotImported(val roots: UnimportedSourceRoots) : SourceRootCoverage
}

/**
 * Source-root coverage of one admitted read authority. A reader that enumerates sources asks before it enumerates,
 * because sources that are not covered can prove neither a complete answer nor an absence.
 */
fun interface SourceRootCoveragePort {
    suspend fun cover(sources: EvidenceSources): SourceRootCoverage
}
