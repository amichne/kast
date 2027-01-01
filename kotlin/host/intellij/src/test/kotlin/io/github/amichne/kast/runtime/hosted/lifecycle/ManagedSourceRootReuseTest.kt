package io.github.amichne.kast.runtime.hosted.lifecycle

import io.github.amichne.kast.distribution.contract.gradle.ManagedImportReuse
import io.github.amichne.kast.kernel.Refinement
import io.github.amichne.kast.workspace.contract.CanonicalWorkspaceRoot
import io.github.amichne.kast.workspace.contract.ImportedWorkspaceModelState
import io.github.amichne.kast.workspace.contract.ModelOwnedSourceRoot
import io.github.amichne.kast.workspace.contract.WorkspaceSearchScopeModel
import io.github.amichne.kast.workspace.contract.WorkspaceSearchScopeModelCompilation
import io.github.amichne.kast.workspace.contract.WorkspaceSourceRootBoundary
import io.github.amichne.kast.workspace.contract.WorkspaceSourceRootKind
import io.github.amichne.kast.workspace.contract.WorkspaceSourceRootProvenance
import io.github.amichne.kast.workspace.intellij.read.NamedGradleSourceScopeFailure
import java.nio.file.Path
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test

/**
 * A build creates a generated source root after the import. Its build files are unchanged, so only this decision keeps
 * a restarted Host from reusing a model that rejects every query meeting that root.
 */
class ManagedSourceRootReuseTest {
    @Test
    fun `an owned root that holds source outside the IDE model makes the saved import stale`() {
        assertEquals(
            ManagedImportReuse.SOURCE_ROOT_UNIMPORTED,
            sourceRootReuse(Refinement.Refined(listOf(generatedRoot()))),
        )
    }

    @Test
    fun `no unimported root holding source keeps the saved import`() {
        assertEquals(ManagedImportReuse.CURRENT, sourceRootReuse(Refinement.Refined(emptyList())))
    }

    @Test
    fun `an unobserved comparison does not prove the saved import current`() {
        for (failure in
            listOf(
                NamedGradleSourceScopeFailure.MODEL_UNAVAILABLE,
                NamedGradleSourceScopeFailure.PROJECT_UNAVAILABLE,
                NamedGradleSourceScopeFailure.CAPTURE_LIMIT,
            )) {
            assertEquals(ManagedImportReuse.SOURCE_ROOTS_UNOBSERVED, sourceRootReuse(Refinement.Rejected(failure)))
        }
    }

    private fun generatedRoot(): ModelOwnedSourceRoot {
        val workspace = Path.of("/workspace")
        val compiled =
            WorkspaceSearchScopeModel.compile(
                (CanonicalWorkspaceRoot.fromCanonicalPath(workspace) as Refinement.Refined).value,
                ImportedWorkspaceModelState.COMPLETE,
                listOf(
                    WorkspaceSourceRootBoundary(
                        ideaModuleName = "management.main",
                        linkedBuildRoot = workspace,
                        gradleProjectPath = ":management",
                        sourceSetName = "main",
                        sourceRoot = workspace.resolve("management/build/generated/sources/version/kotlin"),
                        sourceKind = WorkspaceSourceRootKind.PRODUCTION,
                        provenance = WorkspaceSourceRootProvenance.AUTHORED,
                    )
                ),
            )
        return (compiled as WorkspaceSearchScopeModelCompilation.Compiled).model.sourceRoots.single()
    }
}
