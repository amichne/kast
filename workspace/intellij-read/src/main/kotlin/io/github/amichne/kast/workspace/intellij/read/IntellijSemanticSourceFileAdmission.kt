package io.github.amichne.kast.workspace.intellij.read

import io.github.amichne.kast.symbol.contract.SymbolDiscoverySourceSets
import io.github.amichne.kast.symbol.contract.SymbolGeneratedSourcePolicy
import java.nio.file.Path

/**
 * Detached imported ownership gate, intersected with ProjectFileIndex inside each native read. [generatedSources] is
 * the policy of the read's own scope: a read that includes generated sources must be able to reach them, or its
 * completion would cover files it never searched.
 */
fun interface IntellijSemanticSourceFileAdmission {
    fun admits(
        path: Path,
        sourceSets: SymbolDiscoverySourceSets,
        generatedSources: SymbolGeneratedSourcePolicy,
    ): Boolean
}
