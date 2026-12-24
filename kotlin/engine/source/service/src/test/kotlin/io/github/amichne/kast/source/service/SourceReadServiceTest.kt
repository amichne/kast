package io.github.amichne.kast.source.service

import io.github.amichne.kast.evidence.read.fixtures.readTestGeneration
import io.github.amichne.kast.kernel.Refinement
import io.github.amichne.kast.source.contract.EntitySelection
import io.github.amichne.kast.source.contract.RegionSelection
import io.github.amichne.kast.source.contract.SourceEntityLimit
import io.github.amichne.kast.source.contract.SourceRange
import io.github.amichne.kast.source.contract.SourceReadAnchor
import io.github.amichne.kast.source.contract.SourceReadContext
import io.github.amichne.kast.source.contract.SourceReadContextPort
import io.github.amichne.kast.source.contract.SourceReadPage
import io.github.amichne.kast.source.contract.SourceReadPort
import io.github.amichne.kast.source.contract.SourceReadRejection
import io.github.amichne.kast.source.contract.SourceReadRequest
import io.github.amichne.kast.source.contract.SourceReadResult
import io.github.amichne.kast.source.contract.SourceRegion
import io.github.amichne.kast.source.contract.SourceRegionKind
import io.github.amichne.kast.source.contract.SourceSelector
import io.github.amichne.kast.source.contract.SourceSnapshot
import io.github.amichne.kast.source.contract.SourceTextByteLimit
import io.github.amichne.kast.source.contract.SourceTextIdentity
import io.github.amichne.kast.source.contract.SourceTextProjection
import io.github.amichne.kast.source.contract.TextProjection
import io.github.amichne.kast.source.contract.Utf16CodeUnitCount
import io.github.amichne.kast.source.contract.Utf16CodeUnitOffset
import io.github.amichne.kast.symbol.contract.CanonicalWorkspaceFilePath
import io.github.amichne.kast.symbol.contract.SymbolDiscoveryFileIdentity
import io.github.amichne.kast.workspace.contract.CanonicalWorkspaceRoot
import io.github.amichne.kast.workspace.contract.SemanticReadLease
import io.github.amichne.kast.workspace.contract.WorkspaceStateIdentity
import java.nio.file.Path
import kotlin.coroutines.Continuation
import kotlin.coroutines.EmptyCoroutineContext
import kotlin.coroutines.startCoroutine
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertSame
import org.junit.jupiter.api.Test

class SourceReadServiceTest {
    @Test
    fun `admitted source resources and finite provider rejection survive final authority validation`() {
        val workspace = published(7, "source-state")
        val request = request(workspace, "fun subject() = 1\n")
        val rejection = SourceReadResult.Rejected(SourceReadRejection.COMPILER_ANALYSIS_UNAVAILABLE)
        var inspections = 0
        val port = RecordingSourceReadPort { _, admitted ->
            assertSame(request.resources, admitted.resources)
            rejection
        }
        val service =
            SourceReadService(
                contexts {
                    inspections++
                    workspace
                },
                port,
            )

        assertSame(rejection, runSuspend { service.read(request) })
        assertEquals(2, inspections)
        assertEquals(listOf(request), port.requests)
        assertSame(request.resources, port.requests.single().resources)
    }

    @Test
    fun `current publication admits and preserves one complete provider result`() {
        val workspace = published(7, "source-state")
        val request = request(workspace, "fun subject() = 1\n")
        val expected = complete(request)
        val port = RecordingSourceReadPort { _, _ -> expected }
        val service =
            SourceReadService(
                contexts { workspace },
                port,
            )

        val result = runSuspend { service.read(request) }

        assertEquals(expected, result)
        assertEquals(listOf(request), port.requests)
        assertEquals(workspace, port.contexts.single())
    }

    @Test
    fun `stale selector and moved source state reject before provider execution`() {
        val current = published(8, "source-state")
        val stale = request(published(7, "source-state"), "fun subject() = 1\n")
        val port = RecordingSourceReadPort { _, _ -> error("must not execute") }
        val service =
            SourceReadService(
                contexts { current },
                port,
            )

        assertEquals(
            SourceReadResult.Rejected(SourceReadRejection.SOURCE_SELECTOR_STALE),
            runSuspend { service.read(stale) },
        )

        val wrongState = request(published(8, "old-source-state"), "fun subject() = 1\n")
        assertEquals(
            SourceReadResult.Rejected(SourceReadRejection.SOURCE_STATE_MISMATCH),
            runSuspend { service.read(wrongState) },
        )
        assertEquals(0, port.requests.size)
    }

    @Test
    fun `publication movement during provider read discards otherwise complete evidence`() {
        val first = published(7, "source-state")
        val moved = published(8, "source-state")
        val request = request(first, "fun subject() = 1\n")
        var inspections = 0
        val service =
            SourceReadService(
                contexts {
                    inspections += 1
                    if (inspections == 1) first else moved
                },
                RecordingSourceReadPort { _, _ -> complete(request) },
            )

        assertEquals(
            SourceReadResult.Rejected(SourceReadRejection.STALE_GENERATION),
            runSuspend { service.read(request) },
        )
    }

    @Test
    fun `provider cannot manufacture evidence for a different snapshot`() {
        val workspace = published(7, "source-state")
        val request = request(workspace, "fun subject() = 1\n")
        val wrongRequest = request(workspace, "fun subject() = 2\n")
        val service =
            SourceReadService(
                contexts { workspace },
                RecordingSourceReadPort { _, _ -> complete(wrongRequest) },
            )

        assertEquals(
            "INTERNAL_SNAPSHOT_MISMATCH",
            (runSuspend { service.read(request) } as SourceReadResult.Rejected).reason.name,
        )
    }

    @Test
    fun `request context owner revalidates before returning detached evidence`() {
        val workspace = published(7, "source-state")
        val request = request(workspace, "fun subject() = 1\n")
        var admissions = 0
        val contexts = SourceReadContextPort { authority ->
            assertEquals(workspace.lease, authority)
            admissions += 1
            if (admissions == 1) Refinement.Refined(workspace)
            else Refinement.Rejected(SourceReadRejection.STALE_GENERATION)
        }
        val port = RecordingSourceReadPort { _, _ -> complete(request) }
        val service = SourceReadService(contexts, port)
        assertEquals(
            SourceReadResult.Rejected(SourceReadRejection.STALE_GENERATION),
            runSuspend { service.read(request) },
        )
        assertEquals(2, admissions)
        assertEquals(1, port.requests.size)
    }

    @Test
    fun `context port contradiction remains internal before source work`() {
        val current = published(7, "source-state")
        val wrong = published(8, "source-state")
        val port = RecordingSourceReadPort { _, _ -> error("Invalid context reached source") }
        val service =
            SourceReadService(
                SourceReadContextPort {
                    Refinement.Refined(wrong)
                },
                port,
            )
        assertEquals(
            SourceReadResult.Rejected(SourceReadRejection.INTERNAL_CONTEXT_LEASE_MISMATCH),
            runSuspend { service.read(request(current, "fun subject() = 1\n")) },
        )
        assertEquals(0, port.requests.size)
    }

    @Test
    fun `provider snapshot context contradiction remains internal after source work`() {
        val current = published(7, "source-state")
        val wrong = published(8, "source-state")
        val port = RecordingSourceReadPort { _, _ -> complete(request(wrong, "fun subject() = 1\n")) }
        val service = SourceReadService(contexts { current }, port)
        assertEquals(
            SourceReadResult.Rejected(SourceReadRejection.INTERNAL_SNAPSHOT_CONTEXT_MISMATCH),
            runSuspend { service.read(request(current, "fun subject() = 1\n")) },
        )
        assertEquals(1, port.requests.size)
    }

    private fun request(workspace: SourceReadContext.Published, text: String): SourceReadRequest {
        val selector = rootSelector(workspace, text)
        return SourceReadRequest(
            SourceReadAnchor.Source(selector),
            RegionSelection.Anchor,
            EntitySelection.None,
            TextProjection.Complete,
            SourceEntityLimit.parse(250).refined(),
            SourceTextByteLimit.parse(65_536).refined(),
            SourceReadPage.First,
            resources = sourceTestResources(),
        )
    }

    private fun complete(request: SourceReadRequest): SourceReadResult.Complete {
        val selector = (request.anchor as SourceReadAnchor.Source).selector
        val text =
            "fun subject() = ${if (selector.snapshot.textIdentity ==
            SourceTextIdentity.fromNormalizedCommittedText("fun subject() = 1\n")) "1" else "2"}\n"
        return SourceReadResult.Complete.create(
                selector.snapshot,
                SourceRegion.create(SourceRegionKind.DECLARATION, selector).refined(),
                emptyList(),
                SourceTextProjection.returned(selector, text).refined(),
            )
            .refined()
    }

    private fun rootSelector(workspace: SourceReadContext.Published, text: String): SourceSelector {
        val path =
            CanonicalWorkspaceFilePath.fromCanonicalPath(
                    workspace.lease.workspaceRoot,
                    Path.of("${workspace.lease.workspaceRoot.value}/src/Subject.kt"),
                )
                .refined()
        val snapshot =
            SourceSnapshot.create(
                workspace.lease,
                workspace.sourceState,
                SymbolDiscoveryFileIdentity.Workspace(path),
                SourceTextIdentity.fromNormalizedCommittedText(text),
                Utf16CodeUnitCount.parse(text.length).refined(),
            )
        val range =
            SourceRange.create(
                    snapshot,
                    Utf16CodeUnitOffset.parse(0).refined(),
                    Utf16CodeUnitOffset.parse(text.length).refined(),
                )
                .refined()
        return SourceSelector.issueRoot(range, SourceRegionKind.DECLARATION)
    }

    private fun published(generation: Long, sourceState: String): SourceReadContext.Published =
        SourceReadContext.Published(
            SemanticReadLease(root(), readTestGeneration(generation).refined()),
            WorkspaceStateIdentity.parse(sourceState).refined(),
        )

    /** Admits an expected lease only while a fresh [observe] still holds it. */
    private fun contexts(observe: () -> SourceReadContext.Published): SourceReadContextPort =
        SourceReadContextPort { expected ->
            val observed = observe()
            if (observed.lease == expected) Refinement.Refined(observed)
            else Refinement.Rejected(SourceReadRejection.STALE_GENERATION)
        }

    private fun root(): CanonicalWorkspaceRoot =
        CanonicalWorkspaceRoot.fromCanonicalPath(Path.of("/workspace")).refined()

    private fun <Value, Failure> Refinement<Value, Failure>.refined(): Value =
        when (this) {
            is Refinement.Refined -> value
            is Refinement.Rejected -> error("Expected refined value, got $failure")
        }

    private fun <Value> runSuspend(block: suspend () -> Value): Value {
        var completion: Result<Value>? = null
        block.startCoroutine(
            object : Continuation<Value> {
                override val context = EmptyCoroutineContext

                override fun resumeWith(result: Result<Value>) {
                    completion = result
                }
            }
        )
        return checkNotNull(completion).getOrThrow()
    }
}

private class RecordingSourceReadPort(
    private val result: suspend (SourceReadContext, SourceReadRequest) -> SourceReadResult
) : SourceReadPort {
    val contexts = mutableListOf<SourceReadContext>()
    val requests = mutableListOf<SourceReadRequest>()

    override suspend fun read(
        context: SourceReadContext,
        request: SourceReadRequest,
    ): SourceReadResult {
        contexts += context
        requests += request
        return result(context, request)
    }
}

private fun sourceTestResources(): io.github.amichne.kast.kernel.ResourceBudget =
    io.github.amichne.kast.kernel.ResourceBudget(
        (io.github.amichne.kast.kernel.ResultLimit.parse(1000) as Refinement.Refined).value,
        (io.github.amichne.kast.kernel.WorkUnitLimit.parse(10000) as Refinement.Refined).value,
        (io.github.amichne.kast.kernel.ElapsedTimeLimitMillis.parse(2000) as Refinement.Refined).value,
    )
