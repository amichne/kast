package io.github.amichne.kast.workspace.contract

/**
 * The proof for a test that replaces the coverage check. A test double has no disk and no imported model, so it states
 * the result of a check that it does not run. Production code cannot opt in: the architecture gate lists each caller.
 */
@OptIn(SourceRootCoverageCheck::class) val assumedImported: ImportedSourceRoots = ImportedSourceRoots.observed()

/** The proofs of [count] expanded nodes of a traversal page that a test builds without a read. */
fun assumedExpansions(count: Int): List<ImportedSourceRoots> = List(count) { assumedImported }
