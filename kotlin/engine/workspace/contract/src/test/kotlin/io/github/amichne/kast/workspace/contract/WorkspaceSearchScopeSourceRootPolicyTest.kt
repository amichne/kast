package io.github.amichne.kast.workspace.contract

import java.nio.file.Path
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.assertInstanceOf

class WorkspaceSearchScopeSourceRootPolicyTest {
    @Test
    fun `model retains exact source-set spelling and rejects blank names`() {
        val raw = boundary().copy(sourceSetName = " customMain ")
        val admitted =
            WorkspaceSearchScopeModel.compile(workspaceRoot(), ImportedWorkspaceModelState.COMPLETE, listOf(raw))
        assertEquals(
            raw.sourceSetName,
            assertInstanceOf<WorkspaceSearchScopeModelCompilation.Compiled>(admitted)
                .model
                .sourceRoots
                .single()
                .sourceSet
                .value,
        )
        val rejected =
            WorkspaceSearchScopeModel.compile(
                workspaceRoot(),
                ImportedWorkspaceModelState.COMPLETE,
                listOf(raw.copy(sourceSetName = " ")),
            )
        assertEquals(
            setOf(WorkspaceSearchScopeModelFailure.INVALID_SOURCE_SET_NAME),
            assertInstanceOf<WorkspaceSearchScopeModelCompilation.Rejected>(rejected).failures,
        )
    }

    @Test
    fun `model provenance wins over source-root path names`() {
        val compilation =
            WorkspaceSearchScopeModel.compile(
                workspaceRoot(),
                ImportedWorkspaceModelState.COMPLETE,
                listOf(
                    boundary(
                        sourceRoot = "/workspace/build/generated/authored-by-model",
                        provenance = WorkspaceSourceRootProvenance.AUTHORED,
                    ),
                    boundary(
                        sourceRoot = "/workspace/custom/generated-outside-output",
                        provenance = WorkspaceSourceRootProvenance.GENERATED,
                    ),
                ),
            )

        val model = assertInstanceOf<WorkspaceSearchScopeModelCompilation.Compiled>(compilation).model
        assertEquals(
            mapOf(
                "/workspace/build/generated/authored-by-model" to
                    (WorkspaceSourceRootKind.PRODUCTION to WorkspaceSourceRootProvenance.AUTHORED),
                "/workspace/custom/generated-outside-output" to
                    (WorkspaceSourceRootKind.PRODUCTION to WorkspaceSourceRootProvenance.GENERATED),
            ),
            model.sourceRoots.associate { it.sourceRoot.value to (it.sourceKind to it.provenance) },
        )
    }

    @Test
    fun `incomplete and unknown model ownership fail closed`() {
        val incomplete =
            WorkspaceSearchScopeModel.compile(
                workspaceRoot(),
                ImportedWorkspaceModelState.INCOMPLETE,
                listOf(boundary()),
            )
        assertEquals(
            setOf(WorkspaceSearchScopeModelFailure.MODEL_INCOMPLETE),
            assertInstanceOf<WorkspaceSearchScopeModelCompilation.Rejected>(incomplete).failures,
        )

        val unknown =
            WorkspaceSearchScopeModel.compile(
                workspaceRoot(),
                ImportedWorkspaceModelState.COMPLETE,
                listOf(boundary(provenance = WorkspaceSourceRootProvenance.UNKNOWN)),
            )
        assertTrue(
            WorkspaceSearchScopeModelFailure.UNKNOWN_SOURCE_ROOT_PROVENANCE in
                assertInstanceOf<WorkspaceSearchScopeModelCompilation.Rejected>(unknown).failures
        )

        val unknownKind =
            WorkspaceSearchScopeModel.compile(
                workspaceRoot(),
                ImportedWorkspaceModelState.COMPLETE,
                listOf(boundary(sourceKind = WorkspaceSourceRootKind.UNKNOWN)),
            )
        assertTrue(
            WorkspaceSearchScopeModelFailure.UNKNOWN_SOURCE_ROOT_KIND in
                assertInstanceOf<WorkspaceSearchScopeModelCompilation.Rejected>(unknownKind).failures
        )

        val incoherentKind =
            WorkspaceSearchScopeModel.compile(
                workspaceRoot(),
                ImportedWorkspaceModelState.COMPLETE,
                listOf(
                    boundary(sourceKind = WorkspaceSourceRootKind.PRODUCTION),
                    boundary(sourceKind = WorkspaceSourceRootKind.TEST),
                ),
            )
        assertTrue(
            WorkspaceSearchScopeModelFailure.INCOHERENT_SOURCE_ROOT_KIND in
                assertInstanceOf<WorkspaceSearchScopeModelCompilation.Rejected>(incoherentKind).failures
        )
    }

    @Test
    fun `each project that compiles a source folder owns it`() {
        val shared =
            WorkspaceSearchScopeModel.compile(
                workspaceRoot(),
                ImportedWorkspaceModelState.COMPLETE,
                listOf(boundary(), boundary(ideaModuleName = "other", gradleProjectPath = ":other")),
            )
        val roots = assertInstanceOf<WorkspaceSearchScopeModelCompilation.Compiled>(shared).model.sourceRoots
        assertEquals(setOf("app.main", "other"), roots.map { it.module.value }.toSet())
        assertEquals(2, roots.map { it.project }.distinct().size)
        assertEquals(1, roots.map { it.sourceRoot }.distinct().size)
    }

    private fun workspaceRoot(): CanonicalWorkspaceRoot =
        when (val result = CanonicalWorkspaceRoot.fromCanonicalPath(Path.of("/workspace"))) {
            is io.github.amichne.kast.kernel.Refinement.Refined -> result.value
            is io.github.amichne.kast.kernel.Refinement.Rejected -> error(result.failure)
        }

    private fun boundary(
        ideaModuleName: String = "app.main",
        gradleProjectPath: String = ":app",
        sourceRoot: String = "/workspace/app/src/main/kotlin",
        sourceKind: WorkspaceSourceRootKind = WorkspaceSourceRootKind.PRODUCTION,
        provenance: WorkspaceSourceRootProvenance = WorkspaceSourceRootProvenance.AUTHORED,
    ): WorkspaceSourceRootBoundary =
        WorkspaceSourceRootBoundary(
            ideaModuleName = ideaModuleName,
            linkedBuildRoot = Path.of("/workspace"),
            gradleProjectPath = gradleProjectPath,
            sourceSetName = "main",
            sourceRoot = Path.of(sourceRoot),
            sourceKind = sourceKind,
            provenance = provenance,
        )
}
