package io.github.amichne.kast.relation.service

import io.github.amichne.kast.evidence.read.fixtures.readTestGeneration
import io.github.amichne.kast.kernel.KastObservability
import io.github.amichne.kast.kernel.KastSpanCompletion
import io.github.amichne.kast.kernel.KastSpanCount
import io.github.amichne.kast.kernel.KastSpanFailure
import io.github.amichne.kast.kernel.KastSpanMeasurement
import io.github.amichne.kast.kernel.KastSpanName
import io.github.amichne.kast.kernel.KastSpanObservation
import io.github.amichne.kast.kernel.KastTraceSpan
import io.github.amichne.kast.kernel.Refinement
import io.github.amichne.kast.relation.contract.RelationBatch
import io.github.amichne.kast.relation.contract.RelationByteCount
import io.github.amichne.kast.relation.contract.RelationCompilation
import io.github.amichne.kast.relation.contract.RelationCompilerPort
import io.github.amichne.kast.relation.contract.RelationIncompleteCoverage
import io.github.amichne.kast.relation.contract.RelationLimitation
import io.github.amichne.kast.relation.contract.RelationProviderItemDescriptor
import io.github.amichne.kast.relation.contract.RelationProviderLocator
import io.github.amichne.kast.relation.contract.RelationProviderState
import io.github.amichne.kast.relation.contract.RelationReadRejection
import io.github.amichne.kast.relation.contract.RelationReadResult
import io.github.amichne.kast.relation.contract.RelationRequest
import io.github.amichne.kast.relation.contract.RelationResultCount
import io.github.amichne.kast.relation.contract.RelationWorkCount
import io.github.amichne.kast.symbol.contract.ExactDeclarationTextRange
import io.github.amichne.kast.symbol.contract.SourceRootCoverage
import io.github.amichne.kast.symbol.contract.SourceRootCoveragePort
import io.github.amichne.kast.workspace.contract.CanonicalWorkspaceRoot
import io.github.amichne.kast.workspace.contract.ImportedSourceRoots
import io.github.amichne.kast.workspace.contract.PublishedWorkspace
import io.github.amichne.kast.workspace.contract.ReconciledWorkspace
import io.github.amichne.kast.workspace.contract.SemanticReadLease
import io.github.amichne.kast.workspace.contract.WorkspaceCandidate
import io.github.amichne.kast.workspace.contract.WorkspaceEvidenceKind
import io.github.amichne.kast.workspace.contract.WorkspaceInspectionOperations
import io.github.amichne.kast.workspace.contract.WorkspaceRuntimeState
import io.github.amichne.kast.workspace.contract.WorkspaceStateIdentity
import io.github.amichne.kast.workspace.contract.assumedImported
import java.nio.file.Path
import kotlin.coroutines.Continuation
import kotlin.coroutines.EmptyCoroutineContext
import kotlin.coroutines.startCoroutine
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertInstanceOf
import org.junit.jupiter.api.Test

class RelationServiceTest {
    @Test
    fun `complete compiler evidence remains complete under one current lease`() {
        val workspace = published(19L)
        val request = relationRequest(workspace.readLease)
        val batch = emptyBatch(request)
        val compiler = RecordingCompiler(RelationCompilation.complete(batch))
        val trace = RecordingRelationObservability()
        val service =
            RelationService(
                WorkspaceInspectionOperations { WorkspaceRuntimeState.Ready(workspace) },
                compiler,
                imported,
                trace,
            )

        val result = runSuspend { service.read(request) }

        val complete = assertInstanceOf(RelationReadResult.Complete::class.java, result)
        assertEquals(0, complete.coverage.exactCount.value)
        assertEquals(listOf(request), compiler.requests)
        assertEquals(listOf(KastSpanName.RELATION_READ), trace.names)
        assertEquals(
            listOf(
                KastSpanObservation(
                    KastSpanCompletion.Complete,
                    setOf(
                        KastSpanMeasurement.RecordCount(KastSpanCount.parse(0L).refined()),
                        KastSpanMeasurement.WorkUnitCount(KastSpanCount.parse(0L).refined()),
                    ),
                )
            ),
            trace.observations,
        )
    }

    @Test
    fun `stale root and generation reject before compiler work`() {
        val workspace = published(19L)
        val compiler = RecordingCompiler()
        val trace = RecordingRelationObservability()
        val service =
            RelationService(
                WorkspaceInspectionOperations { WorkspaceRuntimeState.Ready(workspace) },
                compiler,
                imported,
                trace,
            )

        assertEquals(
            RelationReadResult.Rejected(RelationReadRejection.STALE_GENERATION),
            runSuspend { service.read(relationRequest(lease(20L))) },
        )
        assertEquals(
            RelationReadResult.Rejected(RelationReadRejection.WORKSPACE_ROOT_MISMATCH),
            runSuspend { service.read(relationRequest(lease(19L, "/other"))) },
        )
        assertEquals(
            RelationReadResult.Rejected(RelationReadRejection.WORKSPACE_NOT_READY),
            runSuspend {
                RelationService(
                        WorkspaceInspectionOperations { WorkspaceRuntimeState.Reconciling },
                        compiler,
                        imported,
                        trace,
                    )
                    .read(relationRequest(workspace.readLease))
            },
        )
        assertEquals(emptyList<RelationRequest>(), compiler.requests)
        assertEquals(
            listOf(
                rejectedObservation(KastSpanFailure.RELATION_WORKSPACE_MOVED),
                rejectedObservation(KastSpanFailure.RELATION_WORKSPACE_MOVED),
                rejectedObservation(KastSpanFailure.RELATION_WORKSPACE_NOT_READY),
            ),
            trace.observations,
        )
    }

    @Test
    fun `compiler rejection remains typed and records query rejection`() {
        val workspace = published(19L)
        val request = relationRequest(workspace.readLease)
        val trace = RecordingRelationObservability()
        val service =
            RelationService(
                WorkspaceInspectionOperations { WorkspaceRuntimeState.Ready(workspace) },
                RecordingCompiler(),
                imported,
                trace,
            )

        assertEquals(
            RelationReadResult.Rejected(RelationReadRejection.COMPILER_CONTRACT_VIOLATION),
            runSuspend { service.read(request) },
        )
        assertEquals(
            listOf(rejectedObservation(KastSpanFailure.RELATION_QUERY_REJECTED)),
            trace.observations,
        )
    }

    @Test
    fun `workspace movement after compiler work discards relation evidence`() {
        val workspace = published(19L)
        val request = relationRequest(workspace.readLease)
        val states =
            ArrayDeque<WorkspaceRuntimeState>(
                listOf(WorkspaceRuntimeState.Ready(workspace), WorkspaceRuntimeState.Reconciling)
            )
        val service =
            RelationService(
                WorkspaceInspectionOperations { states.removeFirst() },
                RecordingCompiler(RelationCompilation.complete(emptyBatch(request))),
                imported,
            )

        assertEquals(
            RelationReadResult.Rejected(RelationReadRejection.STALE_GENERATION),
            runSuspend { service.read(request) },
        )
    }

    @Test
    fun `qualified empty evidence retains known minimum and continuation`() {
        val workspace = published(19L)
        val request = relationRequest(workspace.readLease)
        val state = pendingReferenceInventory(request)
        val qualified =
            RelationCompilation.qualifiedResumable(
                    emptyBatch(request),
                    setOf(RelationLimitation.PROVIDER_INCOMPLETE),
                    state.providerCursor,
                    state,
                )
                .refined()
        val trace = RecordingRelationObservability()
        val service =
            RelationService(
                WorkspaceInspectionOperations { WorkspaceRuntimeState.Ready(workspace) },
                RecordingCompiler(qualified),
                imported,
                trace,
            )

        val result =
            assertInstanceOf(
                RelationReadResult.Qualified::class.java,
                runSuspend { service.read(request) },
            )

        assertEquals(0, result.coverage.knownMinimum.value)
        val coverage =
            assertInstanceOf(
                RelationIncompleteCoverage.Resumable::class.java,
                result.coverage,
            )
        assertEquals(request.subject.fingerprint, coverage.continuation.subject)
        assertEquals(
            listOf(
                KastSpanObservation(
                    KastSpanCompletion.Qualified,
                    setOf(
                        KastSpanMeasurement.RecordCount(KastSpanCount.parse(0L).refined()),
                        KastSpanMeasurement.WorkUnitCount(KastSpanCount.parse(0L).refined()),
                    ),
                )
            ),
            trace.observations,
        )
    }

    private val imported = SourceRootCoveragePort { SourceRootCoverage.Imported(assumedImported) }

    private fun pendingReferenceInventory(request: RelationRequest): RelationProviderState =
        RelationProviderState.references(
            listOf(
                RelationProviderLocator.Reference(
                    request.subject.file,
                    ExactDeclarationTextRange.parse(71, 72).refined(),
                    RelationProviderItemDescriptor.parse("unvisited-provider-item").refined(),
                )
            )
        )

    private fun emptyBatch(request: RelationRequest): RelationBatch =
        RelationBatch.create(
                request,
                emptyList(),
                RelationByteCount.parse(0L).refined(),
                RelationWorkCount.parse(0L).refined(),
                RelationResultCount.parse(0).refined(),
            )
            .refined()

    private fun published(generation: Long): PublishedWorkspace =
        PublishedWorkspace.publish(
            ReconciledWorkspace.admit(
                    WorkspaceCandidate(root(), WorkspaceStateIdentity("source-state")),
                    WorkspaceEvidenceKind.entries.toSet(),
                )
                .refined(),
            readTestGeneration(generation).refined(),
        )

    private fun lease(
        generation: Long,
        root: String = "/workspace",
    ): SemanticReadLease =
        SemanticReadLease(
            CanonicalWorkspaceRoot.fromCanonicalPath(Path.of(root)).refined(),
            readTestGeneration(generation).refined(),
        )

    private fun root(): CanonicalWorkspaceRoot =
        CanonicalWorkspaceRoot.fromCanonicalPath(Path.of("/workspace")).refined()

    private fun rejectedObservation(failure: KastSpanFailure): KastSpanObservation =
        KastSpanObservation(KastSpanCompletion.Rejected(failure))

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
        private val result: RelationCompilation =
            RelationCompilation.Rejected(
                io.github.amichne.kast.relation.contract.RelationCompilerRejection.COMPILER_CONTRACT_VIOLATION
            )
    ) : RelationCompilerPort {
        val requests = mutableListOf<RelationRequest>()

        override suspend fun read(request: RelationRequest, imported: ImportedSourceRoots): RelationCompilation {
            requests += request
            return result
        }
    }

    private class RecordingRelationObservability : KastObservability {
        val names = mutableListOf<KastSpanName>()
        val observations = mutableListOf<KastSpanObservation>()

        override suspend fun <Value> inSpan(
            name: KastSpanName,
            operation: suspend (KastTraceSpan) -> Value,
        ): Value {
            names += name
            return operation(
                object : KastTraceSpan {
                    override suspend fun <Nested> child(
                        name: KastSpanName,
                        operation: suspend (KastTraceSpan) -> Nested,
                    ): Nested = error("Relation read does not create child spans")

                    override fun observe(observation: KastSpanObservation) {
                        observations += observation
                    }
                }
            )
        }
    }
}
