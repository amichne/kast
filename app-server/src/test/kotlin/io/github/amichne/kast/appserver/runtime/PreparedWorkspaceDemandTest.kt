@file:OptIn(kotlinx.coroutines.ExperimentalCoroutinesApi::class)

package io.github.amichne.kast.appserver.runtime

import io.github.amichne.kast.appserver.ide.ExistingIdeClassName
import io.github.amichne.kast.appserver.ide.ExistingIdeExchange
import io.github.amichne.kast.appserver.ide.ExistingIdeFailure
import io.github.amichne.kast.appserver.ide.ExistingIdeOperation
import io.github.amichne.kast.appserver.ide.HostedMutationOperation
import io.github.amichne.kast.appserver.ide.HostedPlanIdentity
import io.github.amichne.kast.appserver.ide.HostedPresemanticRecovery
import io.github.amichne.kast.distribution.managed.canonicalRootFixture
import io.github.amichne.kast.kernel.Refinement
import io.github.amichne.kast.protocol.contract.ChangeApplyRequest
import io.github.amichne.kast.protocol.contract.GradleJvmRejection
import io.github.amichne.kast.protocol.contract.GradleJvmRejectionReason
import io.github.amichne.kast.protocol.contract.GradleJvmSource
import io.github.amichne.kast.protocol.contract.IdeLifecycleFailure
import io.github.amichne.kast.protocol.contract.IdeLifecycleResult
import io.github.amichne.kast.protocol.contract.IdeProjectDescription
import io.github.amichne.kast.protocol.contract.IdeProjectOwnership
import io.github.amichne.kast.protocol.contract.IdeProjectTarget
import io.github.amichne.kast.protocol.contract.ProtocolText
import io.github.amichne.kast.protocol.wire.presentation.CanonicalJsonDocument
import io.github.amichne.kast.protocol.wire.presentation.OperationPreparation
import io.github.amichne.kast.protocol.wire.presentation.canonicalCliRequestPreparers
import java.nio.file.Path
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.async
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.Serializable
import kotlinx.serialization.serializer
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test

class PreparedWorkspaceDemandTest {
    private val root = canonicalRootFixture(Path.of("/workspace"))
    private val target =
        IdeProjectTarget("00000000-0000-0000-0000-000000000001", "00000000-0000-0000-0000-000000000002", "/workspace")

    @Test
    fun `semantic demand prepares verifies native identity and sends the operation once`() = runTest {
        val calls = mutableListOf<String>()
        val preparations =
            WorkspacePreparations(
                this,
                {
                    calls += "open"
                    IdeLifecycleResult.Opened(target)
                },
            )
        val native = ExistingIdeExchange.Rejected(ExistingIdeFailure.TRANSPORT_REJECTED)
        val demand =
            PreparedWorkspaceDemand(
                preparations,
                {
                    calls += "inspect"
                    IdeLifecycleResult.Inspected(
                        host = target.host,
                        home = "/idea",
                        build = "IU-263.1",
                        projects = listOf(IdeProjectDescription(target, IdeProjectOwnership.MANAGED, 1)),
                        compatibility =
                            io.github.amichne.kast.protocol.contract.HostedCompatibilityDocument(
                                ideBuild = "263.1.1",
                                kotlinPluginBuild = "263.1.1-IJ",
                                hostedPluginVersion = "0.49.0",
                                hostedContract = io.github.amichne.kast.protocol.wire.CanonicalHostedContract.document,
                            ),
                    )
                },
                { prepared, operation ->
                    calls += "query"
                    assertEquals(target, prepared.target)
                    assertEquals(ExistingIdeOperation.Status, operation)
                    native
                },
            )
        val result = async { demand.query(root, ExistingIdeOperation.Status) }
        runCurrent()
        assertEquals(WorkspaceDemandResult.Native(native), result.await())
        assertEquals(listOf("open", "inspect", "query"), calls)
        preparations.close()
    }

    @Test
    fun `blocked preparation preserves exact cause and never inspects or sends semantics`() = runTest {
        val preparations =
            WorkspacePreparations(this, { IdeLifecycleResult.Blocked(IdeLifecycleFailure.TRUST_REQUIRED) })
        val demand =
            PreparedWorkspaceDemand(
                preparations,
                { error("unexpected inspection") },
                { _, _ -> error("unexpected semantic request") },
            )
        val result = async { demand.query(root, ExistingIdeOperation.Status) }
        runCurrent()
        val failure = (result.await() as WorkspaceDemandResult.Rejected).failure as WorkspaceDemandFailure.Operation
        assertEquals(root, failure.root)
        assertEquals(WorkspaceDemandCause.Lifecycle(IdeLifecycleFailure.TRUST_REQUIRED), failure.cause)
        val retained = (preparations.observe(failure.id) as Refinement.Refined).value
        assertEquals(WorkspacePreparationOutcome.Blocked(IdeLifecycleFailure.TRUST_REQUIRED), retained.state.value)
        preparations.close()
    }

    @Test
    fun `JVM selection failure reaches demand and the retained preparation without a semantic request`() = runTest {
        val detail = GradleJvmRejection(GradleJvmRejectionReason.DECLARED_JAVA_UNSUPPORTED, GradleJvmSource.GRADLE_PROPERTY)
        val reason = IdeLifecycleFailure.GRADLE_JVM_UNAVAILABLE
        val preparations = WorkspacePreparations(this, { IdeLifecycleResult.Blocked(reason, gradleJvm = detail) })
        val demand = PreparedWorkspaceDemand(
            preparations,
            { error("unexpected inspection") },
            { _, _ -> error("unexpected semantic request") },
        )
        val result = demand.query(root, ExistingIdeOperation.Status) as WorkspaceDemandResult.Rejected
        val failure = result.failure as WorkspaceDemandFailure.Operation
        assertEquals(WorkspaceDemandCause.Lifecycle(reason, detail), failure.cause)
        val retained = (preparations.observe(failure.id) as Refinement.Refined).value
        assertEquals(WorkspacePreparationState.Blocked(reason, detail), retained.document().outcome)
        assertEquals(WorkspacePreparationActivityOutcome.Blocked(reason, detail), retained.activity().outcome)
        preparations.close()
    }

    @Test
    fun `cancelled demand leaves preparation available to the next caller`() = runTest {
        val opened = CompletableDeferred<IdeLifecycleResult>()
        var opens = 0
        var queries = 0
        val preparations =
            WorkspacePreparations(
                this,
                {
                    opens++
                    opened.await()
                },
            )
        val demand =
            PreparedWorkspaceDemand(
                preparations,
                { inspected(target) },
                { _, _ ->
                    queries++
                    ExistingIdeExchange.Rejected(ExistingIdeFailure.TRANSPORT_REJECTED)
                },
            )
        val first = async { demand.query(root, ExistingIdeOperation.Status) }
        runCurrent()
        first.cancel()
        runCurrent()
        val second = async { demand.query(root, ExistingIdeOperation.Status) }
        opened.complete(IdeLifecycleResult.Opened(target))
        runCurrent()
        assertEquals(
            WorkspaceDemandResult.Native(ExistingIdeExchange.Rejected(ExistingIdeFailure.TRANSPORT_REJECTED)),
            second.await(),
        )
        assertEquals(1, opens)
        assertEquals(1, queries)
        preparations.close()
    }

    @Test
    fun `changed host prepares a fresh incarnation before sending the semantic operation`() = runTest {
        val changed =
            target.copy(host = "00000000-0000-0000-0000-000000000003", project = "00000000-0000-0000-0000-000000000004")
        var opens = 0
        var queries = 0
        val preparations =
            WorkspacePreparations(
                this,
                {
                    opens++
                    IdeLifecycleResult.Opened(if (opens == 1) target else changed)
                },
                capacity = 1,
            )
        val demand =
            PreparedWorkspaceDemand(
                preparations,
                { inspected(changed) },
                { workspace, _ ->
                    queries++
                    assertEquals(changed, workspace.target)
                    ExistingIdeExchange.Rejected(ExistingIdeFailure.TRANSPORT_REJECTED)
                },
            )
        val result = async { demand.query(root, ExistingIdeOperation.Status) }
        runCurrent()
        assertEquals(
            WorkspaceDemandResult.Native(ExistingIdeExchange.Rejected(ExistingIdeFailure.TRANSPORT_REJECTED)),
            result.await(),
        )
        assertEquals(2, opens)
        assertEquals(1, queries)
        assertEquals(
            Refinement.Rejected(WorkspacePreparationFailure.CAPACITY_EXCEEDED),
            preparations.prepare(canonicalRootFixture(Path.of("/other"))),
        )
        preparations.close()
    }

    @Test
    fun `model-change rejection reopens once before replaying a read`() = runTest {
        var opens = 0
        var queries = 0
        val preparations =
            WorkspacePreparations(
                this,
                {
                    opens++
                    IdeLifecycleResult.Opened(target)
                },
            )
        val rejected =
            ExistingIdeExchange.HostRejected(
                CanonicalJsonDocument.generated(serializer<ModelRefreshRejection>()).create(ModelRefreshRejection()),
                HostedPresemanticRecovery.ModelReload,
            )
        val completed = ExistingIdeExchange.Rejected(ExistingIdeFailure.TRANSPORT_REJECTED)
        val demand =
            PreparedWorkspaceDemand(
                preparations,
                { inspected(target) },
                { _, _ -> if (++queries == 1) rejected else completed },
            )
        val name = (ExistingIdeClassName.parse("Subject") as Refinement.Refined).value
        val result = async { demand.query(root, ExistingIdeOperation.Classes(name)) }
        runCurrent()
        assertEquals(WorkspaceDemandResult.Native(completed), result.await())
        assertEquals(2, opens)
        assertEquals(2, queries)
        preparations.close()
    }

    @Test
    fun `prepared request rejects another root and retired host without preparing again`() = runTest {
        val selected = canonicalRootFixture(Path.of("/selected"))
        val original = target.copy(root = selected.path.toString())
        var observed = original
        var opens = 0
        var queries = 0
        val preparations =
            WorkspacePreparations(
                this,
                {
                    opens++
                    IdeLifecycleResult.Opened(original)
                },
            )
        val native = ExistingIdeExchange.Rejected(ExistingIdeFailure.TRANSPORT_REJECTED)
        val demand =
            PreparedWorkspaceDemand(
                preparations,
                { inspected(observed) },
                { workspace, _ ->
                    assertEquals(original, workspace.target)
                    queries++
                    native
                },
            )
        val admission = async { demand.prepare(selected) }
        runCurrent()
        val ready = (admission.await() as Refinement.Refined).value
        assertEquals(WorkspaceDemandResult.Native(native), ready.query(selected, ExistingIdeOperation.Status))
        assertEquals(
            WorkspaceDemandResult.Rejected(
                WorkspaceDemandFailure.Admission(root, WorkspacePreparationFailure.ROOT_REJECTED)
            ),
            ready.query(root, ExistingIdeOperation.Status),
        )
        observed = original.copy(host = "00000000-0000-0000-0000-000000000003")
        val rejected = ready.query(selected, ExistingIdeOperation.Status) as WorkspaceDemandResult.Rejected
        assertEquals(WorkspaceDemandCause.HostChanged, (rejected.failure as WorkspaceDemandFailure.Operation).cause)
        assertEquals(1, opens)
        assertEquals(1, queries)
        preparations.close()
    }

    @Test
    fun `a Host that exited after preparation is reopened for the next read but a mutation is not replayed`() =
        runTest {
            var opens = 0
            var alive = true
            var queries = 0
            val preparations =
                WorkspacePreparations(
                    this,
                    {
                        opens++
                        alive = true
                        IdeLifecycleResult.Opened(target)
                    },
                )
            val native = ExistingIdeExchange.Rejected(ExistingIdeFailure.TRANSPORT_REJECTED)
            val demand =
                PreparedWorkspaceDemand(
                    preparations,
                    {
                        if (alive) inspected(target)
                        else IdeLifecycleResult.Blocked(IdeLifecycleFailure.HOST_UNAVAILABLE)
                    },
                    { _, _ ->
                        queries++
                        native
                    },
                )
            suspend fun send(operation: ExistingIdeOperation): WorkspaceDemandResult {
                val result = async { demand.query(root, operation) }
                runCurrent()
                return result.await()
            }
            assertEquals(WorkspaceDemandResult.Native(native), send(ExistingIdeOperation.Status))
            alive = false
            assertEquals(WorkspaceDemandResult.Native(native), send(ExistingIdeOperation.Status))
            assertEquals(2, opens)
            assertEquals(2, queries)
            alive = false
            val mutation = mutationFixture()
            val rejected = send(mutation) as WorkspaceDemandResult.Rejected
            assertEquals(
                WorkspaceDemandCause.Lifecycle(IdeLifecycleFailure.HOST_UNAVAILABLE),
                (rejected.failure as WorkspaceDemandFailure.Operation).cause,
            )
            assertEquals(2, opens)
            assertEquals(2, queries)
            assertEquals(WorkspaceDemandResult.Native(native), send(ExistingIdeOperation.Status))
            assertEquals(3, opens)
            assertEquals(3, queries)
            preparations.close()
        }

    private fun mutationFixture(): ExistingIdeOperation.Mutation {
        val identity = "plan:" + "a".repeat(64)
        val request =
            (canonicalCliRequestPreparers()
                    .changeApply
                    .prepare(ChangeApplyRequest((ProtocolText.parse(identity) as Refinement.Refined).value))
                    as OperationPreparation.Prepared)
                .request
        return (ExistingIdeOperation.Mutation.admit(
                request,
                HostedMutationOperation.CHANGE_APPLY,
                (HostedPlanIdentity.parse(identity) as Refinement.Refined).value,
            ) as Refinement.Refined)
            .value
    }

    @Serializable
    private data class ModelRefreshRejection(
        val type: String = "HOST_REJECTED",
        val failure: String = "MODEL_REFRESH_REQUIRED",
    )

    private fun inspected(value: IdeProjectTarget) =
        IdeLifecycleResult.Inspected(
            host = value.host,
            home = "/idea",
            build = "IU-263.1",
            projects = listOf(IdeProjectDescription(value, IdeProjectOwnership.MANAGED, 1)),
            compatibility =
                io.github.amichne.kast.protocol.contract.HostedCompatibilityDocument(
                    ideBuild = "263.1.1",
                    kotlinPluginBuild = "263.1.1-IJ",
                    hostedPluginVersion = "0.49.0",
                    hostedContract = io.github.amichne.kast.protocol.wire.CanonicalHostedContract.document,
                ),
        )
}
