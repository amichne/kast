package io.github.amichne.kast.workspace.contract

import io.github.amichne.kast.kernel.Refinement
import java.nio.file.Path

/**
 * The proof for a test that replaces the coverage check. A test double has no disk and no imported model, so it states
 * the result of a check that it does not run. Production code cannot opt in: the architecture gate lists each caller.
 */
@OptIn(SourceRootCoverageCheck::class) val assumedImported: ImportedSourceRoots = ImportedSourceRoots.observed()

/** The proofs of [count] expanded nodes of a traversal page that a test builds without a read. */
fun assumedExpansions(count: Int): List<ImportedSourceRoots> = List(count) { assumedImported }

/** The other result of the check: the one production root of `:core` in [workspace] holds source of no import. */
fun assumedUnimported(sourceRoot: String, workspace: String = "/workspace"): UnimportedSourceRoots {
    val root =
        when (val parsed = CanonicalWorkspaceRoot.fromCanonicalPath(Path.of(workspace))) {
            is Refinement.Refined -> parsed.value
            is Refinement.Rejected -> error("Invalid workspace fixture: ${parsed.failure}")
        }
    val boundary =
        WorkspaceSourceRootBoundary(
            ideaModuleName = "core.main",
            linkedBuildRoot = Path.of(workspace),
            gradleProjectPath = ":core",
            sourceSetName = "main",
            sourceRoot = Path.of(workspace).resolve(sourceRoot),
            sourceKind = WorkspaceSourceRootKind.PRODUCTION,
            provenance = WorkspaceSourceRootProvenance.AUTHORED,
        )
    return when (
        val compiled = WorkspaceSearchScopeModel.compile(root, ImportedWorkspaceModelState.COMPLETE, listOf(boundary))
    ) {
        is WorkspaceSearchScopeModelCompilation.Compiled ->
            UnimportedSourceRoots.of(compiled.model, compiled.model.sourceRoots.single(), emptyList())
        is WorkspaceSearchScopeModelCompilation.Rejected -> error("Invalid source root fixture: $sourceRoot")
    }
}
