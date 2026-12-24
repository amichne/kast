package io.github.amichne.kast.diagnostic.service

import io.github.amichne.kast.diagnostic.contract.DiagnosticScanInventory
import io.github.amichne.kast.diagnostic.contract.DiagnosticScanPage
import io.github.amichne.kast.diagnostic.contract.DiagnosticScanResult
import io.github.amichne.kast.diagnostic.contract.DiagnosticScopeCoverage
import io.github.amichne.kast.diagnostic.contract.DiagnosticScopeQuery
import io.github.amichne.kast.diagnostic.contract.DiagnosticSourceCoverage
import io.github.amichne.kast.evidence.read.fixtures.readTestGeneration
import io.github.amichne.kast.kernel.Refinement
import io.github.amichne.kast.workspace.contract.CanonicalWorkspaceRoot
import io.github.amichne.kast.workspace.contract.ImportedWorkspaceModelState
import io.github.amichne.kast.workspace.contract.SemanticReadLease
import io.github.amichne.kast.workspace.contract.WorkspaceSearchScopeModel
import io.github.amichne.kast.workspace.contract.WorkspaceSearchScopeModelCompilation
import io.github.amichne.kast.workspace.contract.WorkspaceSourceRootBoundary
import io.github.amichne.kast.workspace.contract.WorkspaceSourceRootKind
import io.github.amichne.kast.workspace.contract.WorkspaceSourceRootProvenance
import io.github.amichne.kast.workspace.contract.assumedImported
import java.nio.file.Path
import kotlinx.coroutines.test.runTest
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test

class DiagnosticScanCoverageTest {
    private val workspace = CanonicalWorkspaceRoot.fromCanonicalPath(Path.of("/workspace")).refined()
    private val query =
        DiagnosticScopeQuery.parse(SemanticReadLease(workspace, readTestGeneration(7).refined()), "src").refined()
    private val page =
        DiagnosticScanPage(emptyList(), emptyList(), emptySet(), DiagnosticScanInventory.Exhausted(emptyList()))

    @Test
    fun `a covered scope keeps its complete result`() = runTest {
        val complete = DiagnosticScanResult.Complete(page, assumedImported)

        assertEquals(
            complete,
            DiagnosticScopeCoverage { DiagnosticSourceCoverage.Imported(assumedImported) }.settled(query, complete),
        )
    }

    @Test
    fun `a root that gained source between pages qualifies the last page`() = runTest {
        val model =
            (WorkspaceSearchScopeModel.compile(
                    workspace,
                    ImportedWorkspaceModelState.COMPLETE,
                    listOf(
                        WorkspaceSourceRootBoundary(
                            ideaModuleName = "core.main",
                            linkedBuildRoot = Path.of(workspace.value),
                            gradleProjectPath = ":core",
                            sourceSetName = "main",
                            sourceRoot = Path.of("/workspace/src/java"),
                            sourceKind = WorkspaceSourceRootKind.PRODUCTION,
                            provenance = WorkspaceSourceRootProvenance.AUTHORED,
                        )
                    ),
                ) as WorkspaceSearchScopeModelCompilation.Compiled)
                .model
        val roots = model.sourceRoots.map { it.sourceRoot }

        assertEquals(
            DiagnosticScanResult.Qualified(page.copy(unimportedRoots = roots)),
            DiagnosticScopeCoverage { DiagnosticSourceCoverage.NotImported(roots) }
                .settled(query, DiagnosticScanResult.Complete(page, assumedImported)),
        )
    }

    private fun <T> Refinement<T, *>.refined(): T =
        when (this) {
            is Refinement.Refined -> value
            is Refinement.Rejected -> error("Invalid fixture: $failure")
        }
}
