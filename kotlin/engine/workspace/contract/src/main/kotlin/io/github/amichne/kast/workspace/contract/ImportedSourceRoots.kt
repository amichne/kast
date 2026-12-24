package io.github.amichne.kast.workspace.contract

/**
 * Marks the one construction of [ImportedSourceRoots]. Only a check of the imported model against the owned roots on
 * disk may opt in. The compiler rejects every other caller, and the architecture gate lists each caller that opts in.
 */
@RequiresOptIn(
    level = RequiresOptIn.Level.ERROR,
    message = "Only a source-root coverage check may state that the sources of a read are imported.",
)
@Retention(AnnotationRetention.BINARY)
@Target(AnnotationTarget.FUNCTION)
annotation class SourceRootCoverageCheck

/**
 * Proof that a coverage check found no owned source root with unindexed source among the evidence sources of one read.
 * A complete answer, and a partial answer that the caller accepted, holds this value, so a read that asks for no
 * coverage cannot build either. The value names no scope: it belongs to the read whose result holds it, and it says
 * nothing about a later read or a later state of the disk.
 */
class ImportedSourceRoots private constructor() {
    override fun toString(): String = "ImportedSourceRoots"

    companion object {
        private val observed = ImportedSourceRoots()

        /** Only the coverage check calls this, after it found each owned root of the evidence sources imported. */
        @SourceRootCoverageCheck fun observed(): ImportedSourceRoots = observed
    }
}
