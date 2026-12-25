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

    /**
     * Whether an IDE exclusion covers [path]. Files under an exclusion lie outside every read by design, so their
     * presence on disk is no evidence that a read missed them. An admission without exclusion evidence answers false,
     * which keeps such files as evidence against completion.
     */
    fun excludes(path: Path): Boolean = false

    /** The source of the build that no import can read. A read whose rows could be there is incomplete. */
    fun unread(): UnreadSources = UnreadSources.None
}
