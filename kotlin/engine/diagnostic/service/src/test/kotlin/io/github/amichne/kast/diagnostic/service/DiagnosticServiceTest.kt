package io.github.amichne.kast.diagnostic.service

import io.github.amichne.kast.diagnostic.contract.DiagnosticBatch
import io.github.amichne.kast.diagnostic.contract.DiagnosticCheckRequest
import io.github.amichne.kast.diagnostic.contract.DiagnosticCheckResult
import io.github.amichne.kast.diagnostic.contract.DiagnosticCompilation
import io.github.amichne.kast.diagnostic.contract.DiagnosticCompilerPort
import io.github.amichne.kast.diagnostic.contract.DiagnosticCompilerRejection
import io.github.amichne.kast.diagnostic.contract.DiagnosticLimitation
import io.github.amichne.kast.diagnostic.contract.DiagnosticLimitationReason
import io.github.amichne.kast.diagnostic.contract.DiagnosticReadRejection
import io.github.amichne.kast.diagnostic.contract.DiagnosticScope
import io.github.amichne.kast.diagnostic.contract.DiagnosticScopeCoverage
import io.github.amichne.kast.diagnostic.contract.DiagnosticSourceCoverage
import io.github.amichne.kast.evidence.read.fixtures.readTestGeneration
import io.github.amichne.kast.kernel.Refinement
import io.github.amichne.kast.workspace.contract.CanonicalWorkspaceRoot
import io.github.amichne.kast.workspace.contract.PublishedWorkspace
import io.github.amichne.kast.workspace.contract.ReconciledWorkspace
import io.github.amichne.kast.workspace.contract.SemanticReadLease
import io.github.amichne.kast.workspace.contract.WorkspaceCandidate
import io.github.amichne.kast.workspace.contract.WorkspaceEvidenceKind
import io.github.amichne.kast.workspace.contract.WorkspaceInspectionOperations
import io.github.amichne.kast.workspace.contract.WorkspaceRuntimeState
import io.github.amichne.kast.workspace.contract.WorkspaceStateIdentity
import io.github.amichne.kast.workspace.contract.assumedImported
import io.github.amichne.kast.workspace.contract.assumedUnimported
import java.nio.file.Path
import kotlin.coroutines.Continuation
import kotlin.coroutines.EmptyCoroutineContext
import kotlin.coroutines.startCoroutine
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertInstanceOf
import org.junit.jupiter.api.Test

class DiagnosticServiceTest {
    @Test
    fun `complete compiler evidence remains complete under one current generation`() {
        val workspace = published(19L)
        val request = request(workspace.readLease)
        val compiler = RecordingCompiler(DiagnosticCompilation.complete(DiagnosticBatch.empty(request.scope)))
        val service =
            DiagnosticService(
                WorkspaceInspectionOperations { WorkspaceRuntimeState.Ready(workspace) },
                compiler,
                imported,
            )

        val complete =
            assertInstanceOf(
                DiagnosticCheckResult.Complete::class.java,
                runSuspend { service.check(request) },
            )

        assertEquals(request.scope.files, complete.coverage.analyzedFiles)
        assertEquals(listOf(request.scope), compiler.scopes)
    }

    @Test
    fun `stale generation rejects before compiler work`() {
        val workspace = published(19L)
        val compiler = RecordingCompiler()
        val service =
            DiagnosticService(
                WorkspaceInspectionOperations { WorkspaceRuntimeState.Ready(workspace) },
                compiler,
                imported,
            )

        assertEquals(
            DiagnosticCheckResult.Rejected(DiagnosticReadRejection.STALE_GENERATION),
            runSuspend { service.check(request(lease(20L))) },
        )
        assertEquals(emptyList<DiagnosticScope>(), compiler.scopes)
    }

    @Test
    fun `workspace movement after compiler work discards diagnostic evidence`() {
        val workspace = published(19L)
        val request = request(workspace.readLease)
        val states =
            ArrayDeque<WorkspaceRuntimeState>(
                listOf(WorkspaceRuntimeState.Ready(workspace), WorkspaceRuntimeState.Reconciling)
            )
        val service =
            DiagnosticService(
                WorkspaceInspectionOperations { states.removeFirst() },
                RecordingCompiler(DiagnosticCompilation.complete(DiagnosticBatch.empty(request.scope))),
                imported,
            )

        assertEquals(
            DiagnosticCheckResult.Rejected(DiagnosticReadRejection.STALE_GENERATION),
            runSuspend { service.check(request) },
        )
    }

    @Test
    fun `compiler rejection remains finite public rejection data`() {
        val workspace = published(19L)
        val service =
            DiagnosticService(
                WorkspaceInspectionOperations { WorkspaceRuntimeState.Ready(workspace) },
                RecordingCompiler(
                    DiagnosticCompilation.Rejected(DiagnosticCompilerRejection.WORKSPACE_INDEX_UNAVAILABLE)
                ),
                imported,
            )

        assertEquals(
            DiagnosticCheckResult.Rejected(DiagnosticReadRejection.WORKSPACE_INDEX_UNAVAILABLE),
            runSuspend { service.check(request(workspace.readLease)) },
        )
    }

    @Test
    fun `an unimported root keeps the findings but never completes the check`() {
        val workspace = published(19L)
        val request = request(workspace.readLease)
        val batch = DiagnosticBatch.empty(request.scope)
        val roots = assumedUnimported("src/java")
        val limitation =
            DiagnosticLimitation(request.scope.files.single(), DiagnosticLimitationReason.ANALYSIS_UNAVAILABLE)
        fun checked(compilation: DiagnosticCompilation) = runSuspend {
            DiagnosticService(
                    WorkspaceInspectionOperations { WorkspaceRuntimeState.Ready(workspace) },
                    RecordingCompiler(compilation),
                    { DiagnosticSourceCoverage.NotImported(roots) },
                )
                .check(request)
        }

        assertEquals(
            DiagnosticCheckResult.SourceRootsNotImported(batch, request.scope.files, emptySet(), roots),
            checked(DiagnosticCompilation.complete(batch)),
        )
        assertEquals(
            DiagnosticCheckResult.SourceRootsNotImported(batch, emptyList(), setOf(limitation), roots),
            checked(DiagnosticCompilation.qualified(batch, emptyList(), setOf(limitation)).refined()),
        )
    }

    private val imported = DiagnosticScopeCoverage { DiagnosticSourceCoverage.Imported(assumedImported) }

    private fun request(lease: SemanticReadLease): DiagnosticCheckRequest =
        DiagnosticCheckRequest(
            DiagnosticScope.fromCanonicalPaths(
                    lease,
                    listOf(Path.of("${lease.workspaceRoot.value}/src/Subject.kt")),
                )
                .refined()
        )

    private fun published(generation: Long): PublishedWorkspace =
        PublishedWorkspace.publish(
            ReconciledWorkspace.admit(
                    WorkspaceCandidate(root(), WorkspaceStateIdentity("source-state")),
                    WorkspaceEvidenceKind.entries.toSet(),
                )
                .refined(),
            readTestGeneration(generation).refined(),
        )

    private fun lease(generation: Long): SemanticReadLease =
        SemanticReadLease(
            root(),
            readTestGeneration(generation).refined(),
        )

    private fun root(): CanonicalWorkspaceRoot =
        CanonicalWorkspaceRoot.fromCanonicalPath(Path.of("/workspace")).refined()

    private fun <T> runSuspend(block: suspend () -> T): T {
        var outcome: Result<T>? = null
        block.startCoroutine(
            object : Continuation<T> {
                override val context = EmptyCoroutineContext

                override fun resumeWith(result: Result<T>) {
                    outcome = result
                }
            }
        )
        return checkNotNull(outcome).getOrThrow()
    }

    private fun <Strong, Failure> Refinement<Strong, Failure>.refined(): Strong =
        when (this) {
            is Refinement.Refined -> value
            is Refinement.Rejected -> error(failure.toString())
        }

    private class RecordingCompiler(
        private val result: DiagnosticCompilation =
            DiagnosticCompilation.Rejected(DiagnosticCompilerRejection.COMPILER_CONTRACT_VIOLATION)
    ) : DiagnosticCompilerPort {
        val scopes = mutableListOf<DiagnosticScope>()

        override suspend fun check(scope: DiagnosticScope): DiagnosticCompilation {
            scopes += scope
            return result
        }
    }
}
