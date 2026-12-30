package io.github.amichne.kast.coordinator.runtime

import io.github.amichne.kast.coordinator.DaemonOperationCall
import io.github.amichne.kast.coordinator.directOperation
import io.github.amichne.kast.coordinator.ide.HostAttempt
import io.github.amichne.kast.coordinator.ide.HostIncarnation
import io.github.amichne.kast.coordinator.ide.HostOperation
import io.github.amichne.kast.coordinator.ide.HostedMutationOperation
import io.github.amichne.kast.coordinator.ide.HostedPlanIdentity
import io.github.amichne.kast.coordinator.ide.HostedPresemanticRecovery
import io.github.amichne.kast.coordinator.ide.ObservedHost
import io.github.amichne.kast.coordinator.query.PublicToolContract
import io.github.amichne.kast.kernel.Refinement
import io.github.amichne.kast.protocol.contract.ChangeApplyRequest
import io.github.amichne.kast.protocol.contract.IdeLifecycleResult
import io.github.amichne.kast.protocol.contract.ProtocolText
import io.github.amichne.kast.protocol.registry.PublicToolIdentity
import io.github.amichne.kast.protocol.wire.presentation.OperationPreparation
import io.github.amichne.kast.protocol.wire.presentation.canonicalCliRequestPreparers
import java.util.concurrent.CompletableFuture
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.Serializable
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertSame
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.assertInstanceOf

class PreparedWorkspaceReadinessRetryTest {
    @Test
    fun `prepared read asks for the same change after at most two preparations and retains the exact target`() =
        runTest {
            val fixture = RetryCase()
            val preparations = WorkspacePreparations(this, fixture::open)
            try {
                val rejection = fixture.decode(ModelReloadDocument())
                val attempts = mutableListOf<HostAttempt>()
                val demand =
                    PreparedWorkspaceDemand(preparations, { fixture.inspected() }) { workspace, attempt ->
                        assertEquals(fixture.target, workspace.target)
                        attempts += attempt
                        rejection
                    }
                val ready = assertInstanceOf<Refinement.Refined<WorkspaceDemand>>(demand.prepare(fixture.root)).value
                assertEquals(WorkspaceDemandResult.Native(rejection), ready.query(fixture.root, fixture.read))
                assertEquals(3, fixture.opens)
                val needs = assertInstanceOf<HostedPresemanticRecovery.ModelReload>(rejection.recovery).needs
                val repeats = HostAttempt.Preparation.entries.map { HostAttempt.AfterImport(fixture.read, needs, it) }
                assertEquals(listOf(HostAttempt.First(fixture.read)) + repeats, attempts)
            } finally {
                preparations.close()
            }
        }

    @Test
    fun `retained authority reloads again after its recovered record is rejected by a later model reload`() = runTest {
        val fixture = RetryCase()
        val preparations = WorkspacePreparations(this, fixture::open)
        try {
            val rejection = fixture.decode(ModelReloadDocument())
            val demand =
                PreparedWorkspaceDemand(preparations, { fixture.inspected() }) { workspace, _ ->
                    assertEquals(fixture.target, workspace.target)
                    if (++fixture.invocations % 2 == 1) rejection else fixture.completed
                }
            val ready = (demand.prepare(fixture.root) as Refinement.Refined).value
            assertEquals(WorkspaceDemandResult.Native(fixture.completed), ready.query(fixture.root, fixture.read))
            assertEquals(2, fixture.opens)
            assertEquals(WorkspaceDemandResult.Native(fixture.completed), ready.query(fixture.root, fixture.read))
            assertEquals(3, fixture.opens)
            assertEquals(4, fixture.invocations)
        } finally {
            preparations.close()
        }
    }

    @Test
    fun `prepared reads retry only moved freshness at the stages that restart a read`() = runTest {
        for (stage in listOf("EPOCH_OBSERVATION", "MODEL_CAPTURE", "CONTENT_REVALIDATION")) {
            val fixture = RetryCase()
            val preparations = WorkspacePreparations(this, fixture::open)
            try {
                val rejection = fixture.decode(FreshnessDocument(stage = stage))
                val demand =
                    PreparedWorkspaceDemand(preparations, { fixture.inspected() }) { workspace, _ ->
                        assertEquals(fixture.target, workspace.target)
                        if (++fixture.invocations == 1) rejection else fixture.completed
                    }
                val ready = (demand.prepare(fixture.root) as Refinement.Refined).value
                assertEquals(WorkspaceDemandResult.Native(fixture.completed), ready.query(fixture.root, fixture.read))
                assertEquals(2, fixture.invocations)
            } finally {
                preparations.close()
            }
        }
    }

    @Test
    fun `retry exhaustion preserves the second rejection without a third invocation`() = runTest {
        val fixture = RetryCase()
        val preparations = WorkspacePreparations(this, fixture::open)
        try {
            val first = fixture.decode(ModelReloadDocument())
            val rejection = fixture.decode(FreshnessDocument())
            val demand =
                PreparedWorkspaceDemand(preparations, { fixture.inspected() }) { _, _ ->
                    if (++fixture.invocations == 1) first else rejection
                }
            val ready = (demand.prepare(fixture.root) as Refinement.Refined).value
            assertEquals(WorkspaceDemandResult.Native(rejection), ready.query(fixture.root, fixture.read))
            assertEquals(2, fixture.invocations)
            assertEquals(2, fixture.opens)
        } finally {
            preparations.close()
        }
    }

    @Test
    fun `unbound readiness retry must not fall through to a replacement host after an operation was sent`() = runTest {
        val fixture = RetryCase()
        var observed = fixture.target
        val changed = fixture.target.copy(host = "00000000-0000-0000-0000-000000000003")
        val preparations =
            WorkspacePreparations(
                this,
                {
                    if (++fixture.opens > 1) observed = changed
                    IdeLifecycleResult.Opened(observed)
                },
            )
        try {
            val rejection = fixture.decode(ModelReloadDocument())
            val demand =
                PreparedWorkspaceDemand(preparations, { fixture.inspected(observed) }) { workspace, _ ->
                    fixture.invocations++
                    assertEquals(fixture.target, workspace.target)
                    rejection
                }
            val result = demand.query(fixture.root, fixture.read) as WorkspaceDemandResult.Rejected
            assertEquals(WorkspaceDemandCause.HostChanged, (result.failure as WorkspaceDemandFailure.Operation).cause)
            assertEquals(1, fixture.invocations)
            assertEquals(2, fixture.opens)
        } finally {
            preparations.close()
        }
    }

    @Test
    fun `three concurrent prepared public reads recover once from overlapping cold refreshes`() = runTest {
        val fixture = RetryCase()
        val preparations = WorkspacePreparations(this, fixture::open)
        try {
            val identity = PublicToolIdentity.QUERY_SYMBOLS
            val arguments = PublicToolContract.examples(identity).examples.getValue("runByName").value
            val admitted = (PublicToolContract.admit(identity, arguments) as Refinement.Refined).value
            val operations =
                List(3) { (directOperation(DaemonOperationCall.PublicTool(admitted)) as Refinement.Refined).value }
            val attempts = mutableMapOf<HostOperation, Int>()
            val firstAttempts = CompletableDeferred<Unit>()
            val rejection = fixture.decode(FreshnessDocument(), operations.first())
            val demand =
                PreparedWorkspaceDemand(preparations, { fixture.inspected() }) { workspace, sent ->
                    val operation = sent.operation
                    assertEquals(fixture.target, workspace.target)
                    val attempt = attempts.getOrDefault(operation, 0) + 1
                    attempts[operation] = attempt
                    if (attempts.size == 3) firstAttempts.complete(Unit)
                    if (attempt == 1) {
                        firstAttempts.await()
                        rejection
                    } else fixture.completed
                }
            val ready = operations.map { (demand.prepare(fixture.root) as Refinement.Refined).value }
            assertEquals(1, fixture.opens)
            val results =
                operations
                    .mapIndexed { index, operation -> async { ready[index].query(fixture.root, operation) } }
                    .awaitAll()
            assertEquals(List(3) { WorkspaceDemandResult.Native(fixture.completed) }, results)
            assertEquals(List(3) { 2 }, operations.map { attempts.getValue(it) })
            assertEquals(2, fixture.opens)
        } finally {
            preparations.close()
        }
    }

    @Test
    fun `readiness retry never retargets a retired captured host`() = runTest {
        val fixture = RetryCase()
        val changed = fixture.target.copy(host = "00000000-0000-0000-0000-000000000003")
        val preparations =
            WorkspacePreparations(
                this,
                {
                    fixture.opens++
                    IdeLifecycleResult.Opened(if (fixture.opens == 1) fixture.target else changed)
                },
            )
        try {
            val rejection = fixture.decode(ModelReloadDocument())
            val demand =
                PreparedWorkspaceDemand(preparations, { fixture.inspected() }) { _, _ ->
                    fixture.invocations++
                    rejection
                }
            val ready = (demand.prepare(fixture.root) as Refinement.Refined).value
            val result = ready.query(fixture.root, fixture.read) as WorkspaceDemandResult.Rejected
            assertEquals(WorkspaceDemandCause.HostChanged, (result.failure as WorkspaceDemandFailure.Operation).cause)
            assertEquals(1, fixture.invocations)
            assertEquals(2, fixture.opens)
        } finally {
            preparations.close()
        }
    }

    @Test
    fun `mutations and other freshness failures are never replayed`() = runTest {
        val fixture = RetryCase()
        val identity = "plan:" + "a".repeat(64)
        val request =
            (canonicalCliRequestPreparers()
                    .changeApply
                    .prepare(ChangeApplyRequest((ProtocolText.parse(identity) as Refinement.Refined).value))
                    as OperationPreparation.Prepared)
                .request
        val mutation =
            (HostOperation.Mutation.admit(
                    request,
                    HostedMutationOperation.CHANGE_APPLY,
                    (HostedPlanIdentity.parse(identity) as Refinement.Refined).value,
                ) as Refinement.Refined)
                .value
        val cases =
            listOf(
                mutation to fixture.decode(ModelReloadDocument()),
                mutation to fixture.decode(FreshnessDocument()),
                fixture.read to fixture.decode(FreshnessDocument(detail = "INDEXING")),
                fixture.read to fixture.decode(FreshnessDocument(stage = "SEMANTIC_READ")),
                fixture.read to fixture.decode(FreshnessDocument(failure = "CANCELLED")),
                HostOperation.Status to fixture.decode(ModelReloadDocument()),
            )
        for ((operation, rejection) in cases) {
            val preparations = WorkspacePreparations(this, fixture::open)
            try {
                fixture.invocations = 0
                val demand =
                    PreparedWorkspaceDemand(preparations, { fixture.inspected() }) { _, _ ->
                        fixture.invocations++
                        rejection
                    }
                val ready = (demand.prepare(fixture.root) as Refinement.Refined).value
                assertEquals(WorkspaceDemandResult.Native(rejection), ready.query(fixture.root, operation))
                assertEquals(1, fixture.invocations)
            } finally {
                preparations.close()
            }
        }
    }

    @Test
    fun `cancellation during retry propagates without another preparation or invocation`() = runTest {
        val fixture = RetryCase()
        val preparations = WorkspacePreparations(this, fixture::open)
        try {
            val rejection = fixture.decode(ModelReloadDocument())
            val cancelled = CancellationException("caller cancelled")
            val demand =
                PreparedWorkspaceDemand(preparations, { fixture.inspected() }) { _, _ ->
                    if (++fixture.invocations == 1) rejection else throw cancelled
                }
            val ready = (demand.prepare(fixture.root) as Refinement.Refined).value
            try {
                val _ = ready.query(fixture.root, fixture.read)
                error("Expected cancellation")
            } catch (observed: CancellationException) {
                assertSame(cancelled, observed)
            }
            assertEquals(2, fixture.invocations)
            assertEquals(2, fixture.opens)
        } finally {
            preparations.close()
        }
    }

    @Test
    fun `retained authority confirms its exact target and rejects a project-only change without semantics`() = runTest {
        val fixture = RetryCase()
        var observed = fixture.target
        val preparations = WorkspacePreparations(this, fixture::open)
        try {
            val demand =
                PreparedWorkspaceDemand(preparations, { fixture.inspected(observed) }) { _, _ ->
                    error("unexpected semantic request")
                }
            val incarnation = HostIncarnation("/idea", "/profile", "lifetime", 1, 1, "/idea/bin/idea")
            val prepared =
                demand.prepareWithHost(fixture.root) { selected ->
                    Refinement.Refined(ObservedHost.Adopted(incarnation, selected, CompletableFuture()))
                }
            val authority = (prepared as Refinement.Refined).value
            assertEquals(Refinement.Refined(Unit), authority.confirmReady())

            // The same Host stays alive, but the project at this root was reopened with another identity.
            observed = fixture.target.copy(project = "00000000-0000-0000-0000-000000000005")
            val stale = (authority.confirmReady() as Refinement.Rejected).failure
            assertEquals(
                WorkspaceDemandFailure.Operation(
                    authority.preparationId,
                    fixture.root,
                    WorkspaceDemandCause.HostChanged,
                ),
                stale,
            )
            assertEquals(1, fixture.opens)

            observed = fixture.target
            assertTrue(demand.prepare(fixture.root) is Refinement.Refined)
            assertEquals(2, fixture.opens)
        } finally {
            preparations.close()
        }
    }
}

@Serializable
private data class FreshnessDocument(
    val schemaVersion: Int = 1,
    val outcome: String = "rejected",
    val failure: String = "FRESHNESS_REJECTED",
    val detail: String = "MOVED",
    val stage: String = "CONTENT_REVALIDATION",
)
