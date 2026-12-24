package io.github.amichne.kast.query.protocol

import io.github.amichne.kast.diagnostic.contract.DiagnosticScanCheckpoint
import io.github.amichne.kast.diagnostic.contract.DiagnosticScanInventory
import io.github.amichne.kast.diagnostic.contract.DiagnosticScanOperations
import io.github.amichne.kast.diagnostic.contract.DiagnosticScanPage
import io.github.amichne.kast.diagnostic.contract.DiagnosticScanRequest
import io.github.amichne.kast.diagnostic.contract.DiagnosticScanResult
import io.github.amichne.kast.diagnostic.contract.DiagnosticScanStop
import io.github.amichne.kast.diagnostic.contract.DiagnosticScope
import io.github.amichne.kast.diagnostic.contract.DiagnosticScopeQuery
import io.github.amichne.kast.diagnostic.contract.DiagnosticSourceCoverage
import io.github.amichne.kast.evidence.read.fixtures.readTestGeneration
import io.github.amichne.kast.kernel.ElapsedTimeLimitMillis
import io.github.amichne.kast.kernel.OperationOutcome
import io.github.amichne.kast.kernel.Refinement
import io.github.amichne.kast.kernel.ResourceBudget
import io.github.amichne.kast.kernel.ResultLimit
import io.github.amichne.kast.kernel.WorkUnitLimit
import io.github.amichne.kast.protocol.contract.DiagnosticCheckRejection
import io.github.amichne.kast.protocol.contract.DiagnosticCheckRequest
import io.github.amichne.kast.protocol.contract.ProtocolCount
import io.github.amichne.kast.protocol.contract.ProtocolText
import io.github.amichne.kast.workspace.contract.CanonicalSourceRoot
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
import org.junit.jupiter.api.Assertions.assertInstanceOf
import org.junit.jupiter.api.Test

/** Source created in an unimported root moves no lease, so only the coverage can tell a retained page is outdated. */
class DiagnosticUnimportedRootReplayTest {
    private val workspace = CanonicalWorkspaceRoot.fromCanonicalPath(Path.of("/workspace")).refined()
    private val lease = SemanticReadLease(workspace, readTestGeneration(7).refined())
    private val query = DiagnosticScopeQuery.parse(lease, "src").refined()
    private val root =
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
            .sourceRoots
            .single()
            .sourceRoot
    private val budget =
        ResourceBudget(
            ResultLimit.parse(1).refined(),
            WorkUnitLimit.parse(10).refined(),
            ElapsedTimeLimitMillis.parse(1000).refined(),
        )
    private val request = DiagnosticCheckRequest(ProtocolText.parse("src").refined(), ProtocolCount.parse(1).refined())
    private val file =
        DiagnosticScope.fromCanonicalPaths(lease, listOf(Path.of("/workspace/src/A.kt"))).refined().files.single()
    private val page =
        DiagnosticScanPage(emptyList(), listOf(file), emptySet(), DiagnosticScanInventory.Exhausted(listOf(file)))
    private var unimported = emptyList<CanonicalSourceRoot>()
    private var scans = 0

    @Test
    fun `a new unimported root ends the replay of a complete check`() = runTest {
        val protocol = protocol { settled() }

        assertInstanceOf(OperationOutcome.Complete::class.java, protocol.execute(request, lease, budget))
        assertInstanceOf(OperationOutcome.Complete::class.java, protocol.execute(request, lease, budget))
        assertEquals(1, scans)

        unimported = listOf(root)
        assertInstanceOf(OperationOutcome.Qualified::class.java, protocol.execute(request, lease, budget))
        assertEquals(2, scans)
    }

    @Test
    fun `a retained complete page is stale once its scope holds an unimported root`() = runTest {
        val protocol = protocol { scan ->
            when (scan) {
                is DiagnosticScanRequest.First ->
                    DiagnosticScanResult.Advancing(
                        page.copy(analyzedFiles = emptyList(), inventory = DiagnosticScanInventory.Enumerating),
                        object : DiagnosticScanCheckpoint {
                            override val query = this@DiagnosticUnimportedRootReplayTest.query
                            override val retainedBytes = 100L
                        },
                        DiagnosticScanStop.AnalysisPending,
                    )
                is DiagnosticScanRequest.Resume -> settled()
            }
        }
        val first = protocol.execute(request, lease, budget) as OperationOutcome.Qualified
        val next = request.copy(continuation = first.qualification.continuation)
        assertInstanceOf(OperationOutcome.Complete::class.java, protocol.execute(next, lease, budget))

        unimported = listOf(root)
        assertEquals(
            OperationOutcome.Rejected(DiagnosticCheckRejection.STALE_CONTINUATION),
            protocol.execute(next, lease, budget),
        )
    }

    private fun settled(): DiagnosticScanResult =
        if (unimported.isEmpty()) DiagnosticScanResult.Complete(page, assumedImported)
        else DiagnosticScanResult.Qualified(page.copy(unimportedRoots = unimported))

    private fun protocol(scan: (DiagnosticScanRequest) -> DiagnosticScanResult) =
        CanonicalDiagnosticCheckProtocol(
            DiagnosticScanOperations { scanned, _ ->
                scans++
                scan(scanned)
            },
            { DiagnosticSourceCoverage.NotImported(unimported) },
            CanonicalQueryReferences(),
            DiagnosticCheckpointStore(),
        )

    private fun <T> Refinement<T, *>.refined(): T =
        when (this) {
            is Refinement.Refined -> value
            is Refinement.Rejected -> error("Invalid fixture: $failure")
        }
}
