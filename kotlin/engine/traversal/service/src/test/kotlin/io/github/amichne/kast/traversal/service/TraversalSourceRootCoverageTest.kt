package io.github.amichne.kast.traversal.service

import io.github.amichne.kast.relation.contract.RelationReadResult
import io.github.amichne.kast.traversal.contract.TraversalResult
import io.github.amichne.kast.workspace.contract.ImportedWorkspaceModelState
import io.github.amichne.kast.workspace.contract.UnimportedSourceRoots
import io.github.amichne.kast.workspace.contract.WorkspaceSearchScopeModel
import io.github.amichne.kast.workspace.contract.WorkspaceSearchScopeModelCompilation
import io.github.amichne.kast.workspace.contract.WorkspaceSourceRootBoundary
import io.github.amichne.kast.workspace.contract.WorkspaceSourceRootKind
import io.github.amichne.kast.workspace.contract.WorkspaceSourceRootProvenance
import java.nio.file.Path
import kotlinx.coroutines.test.runTest
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test

/** A walk is as complete as its least covered hop. */
class TraversalSourceRootCoverageTest {
    private val fixture = TraversalTestFixture()
    private val a = fixture.selector("a", 10)
    private val b = fixture.selector("b", 20)

    @Test
    fun `a hop over an unimported source root rejects the walk with every named root`() = runTest {
        val model =
            (WorkspaceSearchScopeModel.compile(
                    a.lease.workspaceRoot,
                    ImportedWorkspaceModelState.COMPLETE,
                    listOf(
                        WorkspaceSourceRootBoundary(
                            ideaModuleName = "core.main",
                            linkedBuildRoot = Path.of(a.lease.workspaceRoot.value),
                            gradleProjectPath = ":core",
                            sourceSetName = "main",
                            sourceRoot = Path.of(a.lease.workspaceRoot.value, "core/src/main/java"),
                            sourceKind = WorkspaceSourceRootKind.PRODUCTION,
                            provenance = WorkspaceSourceRootProvenance.AUTHORED,
                        )
                    ),
                ) as WorkspaceSearchScopeModelCompilation.Compiled)
                .model
        val roots = UnimportedSourceRoots.of(model, model.sourceRoots.single(), emptyList())
        val operations =
            traversalOperations(
                { request ->
                    if (request.subject.fingerprint.value == a.fingerprint.value)
                        fixture.completeRelationResult(request, listOf(fixture.endpoint(request.subject, b)))
                    else RelationReadResult.SourceRootsNotImported(roots)
                },
                TraversalNanoClock { 0L },
            )

        val result = operations.run(fixture.plan(a, oneHop = fixture.relationBudget()))

        assertEquals(TraversalResult.SourceRootsNotImported(roots), result)
    }
}
