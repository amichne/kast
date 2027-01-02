package io.github.amichne.kast.runtime.hosted.lifecycle

import io.github.amichne.kast.kernel.ElapsedTimeAllowance
import io.github.amichne.kast.kernel.Refinement
import io.github.amichne.kast.protocol.contract.IdeLifecycleFailure
import io.github.amichne.kast.protocol.contract.IdeLifecycleResult
import io.github.amichne.kast.protocol.contract.IdeProjectTarget
import io.github.amichne.kast.protocol.contract.WorkspaceInspectionReadinessReason
import io.github.amichne.kast.runtime.hosted.workspace.ModelInputDemand
import io.github.amichne.kast.workspace.contract.CanonicalWorkspaceRoot
import io.github.amichne.kast.workspace.contract.WorkspaceCapabilityReadiness
import io.github.amichne.kast.workspace.contract.WorkspaceReadinessFixture
import io.github.amichne.kast.workspace.contract.WorkspaceReadinessNextAction
import io.github.amichne.kast.workspace.contract.WorkspaceReadinessReason
import java.nio.file.Path
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.delay
import kotlinx.coroutines.test.runTest
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.assertInstanceOf

/** Real readiness policy and coroutine deadline; detached observations do not reproduce an IDE. */
@OptIn(ExperimentalCoroutinesApi::class)
class IdeLifecycleReadinessTest {
    @Test
    fun `indefinite readiness stops when the editor project is disposed`() = runTest {
        val operation =
            (NativeWorkspacePreparation.admit("parent", null, { testScheduler.currentTime * NANOS_PER_MILLI })
                    as Refinement.Refined)
                .value
        val result =
            IdeLifecycleReadiness(
                    isDisposed = { testScheduler.currentTime >= 200 },
                    target = target,
                    observe = {
                        WorkspaceCapabilityReadiness.Pending(
                            facts.identity,
                            WorkspaceReadinessReason.INDEXING,
                            WorkspaceReadinessNextAction.OBSERVE_AGAIN,
                        )
                    },
                    modelReload = ModelReload.Allowed { error("Indexing cannot select a reload") },
                    operation = operation,
                )
                .await()
        assertEquals(IdeLifecycleResult.Blocked(IdeLifecycleFailure.DISPOSED), result)
        assertEquals(200, testScheduler.currentTime)
    }

    private val facts =
        WorkspaceReadinessFixture(
            (CanonicalWorkspaceRoot.fromCanonicalPath(Path.of("/workspace")) as Refinement.Refined).value
        )
    private val target = IdeProjectTarget("host", "project", "/workspace")

    private fun missing() =
        WorkspaceCapabilityReadiness.Unavailable(
            facts.identity,
            WorkspaceReadinessReason.MODEL_INCOMPLETE,
            WorkspaceReadinessNextAction.REFRESH_MODEL,
        )

    @Test
    fun `settled model obligation gets one reload and fresh admission within remaining parent budget`() = runTest {
        val operation =
            (NativeWorkspacePreparation.admit("parent", 1000, { testScheduler.currentTime * NANOS_PER_MILLI })
                    as Refinement.Refined)
                .value
        delay(400)
        var current: WorkspaceCapabilityReadiness = missing()
        var reloads = 0
        val result =
            IdeLifecycleReadiness(
                    isDisposed = { false },
                    target = target,
                    observe = { current },
                    modelReload =
                        ModelReload.Allowed {
                            reloads++
                            val remaining =
                                assertInstanceOf<Refinement.Refined<ElapsedTimeAllowance>>(operation.remaining())
                            assertEquals(600, remaining.value.protocolMillis())
                            delay(100)
                            current = facts.ready()
                            IdeLifecycleResult.Synced(target)
                        },
                    operation = operation,
                )
                .await()
        assertEquals(IdeLifecycleResult.Opened(target), result)
        assertEquals(1, reloads)
        // Ready first holds at 500 and must persist through the settle window.
        assertEquals(700, testScheduler.currentTime)
    }

    @Test
    fun `a second wait settles again and cannot repeat the reload`() = runTest {
        val operation =
            (NativeWorkspacePreparation.admit("parent", 5000, { testScheduler.currentTime * NANOS_PER_MILLI })
                    as Refinement.Refined)
                .value
        var current: WorkspaceCapabilityReadiness = missing()
        var reloads = 0
        val readiness =
            IdeLifecycleReadiness(
                isDisposed = { false },
                target = target,
                observe = { current },
                modelReload =
                    ModelReload.Allowed {
                        reloads++
                        current = facts.ready()
                        IdeLifecycleResult.Synced(target)
                    },
                operation = operation,
            )
        assertEquals(IdeLifecycleResult.Opened(target), readiness.await())
        val settled = testScheduler.currentTime

        assertEquals(IdeLifecycleResult.Opened(target), readiness.await())
        assertEquals(200, testScheduler.currentTime - settled)

        current = missing()
        assertEquals(IdeLifecycleResult.Blocked(IdeLifecycleFailure.MODEL_RELOAD_REQUIRED), readiness.await())
        assertEquals(1, reloads)
    }

    @Test
    fun `a completed reload cannot admit a project after the parent deadline`() = runTest {
        var now = 0L
        val operation = (NativeWorkspacePreparation.admit("parent", 500, { now }) as Refinement.Refined).value
        var observations = 0
        val result =
            IdeLifecycleReadiness(
                    isDisposed = { false },
                    target = target,
                    observe = { if (++observations == 1) missing() else facts.ready() },
                    modelReload =
                        ModelReload.Allowed {
                            now = 500 * NANOS_PER_MILLI
                            IdeLifecycleResult.Synced(target)
                        },
                    operation = operation,
                )
                .await()
        assertEquals(IdeLifecycleResult.Blocked(IdeLifecycleFailure.DEADLINE_EXCEEDED), result)
        assertEquals(1, observations)
    }

    @Test
    fun `indexing observed after a reload waits for new readiness evidence`() = runTest {
        val operation =
            (NativeWorkspacePreparation.admit("parent", 1000, { testScheduler.currentTime * NANOS_PER_MILLI })
                    as Refinement.Refined)
                .value
        val indexing =
            WorkspaceCapabilityReadiness.Pending(
                facts.identity,
                WorkspaceReadinessReason.INDEXING,
                WorkspaceReadinessNextAction.OBSERVE_AGAIN,
            )
        val evidence = ArrayDeque(listOf(missing(), indexing, facts.ready()))
        val observedAt = mutableListOf<Long>()
        val result =
            IdeLifecycleReadiness(
                    isDisposed = { false },
                    target = target,
                    observe = {
                        observedAt.add(testScheduler.currentTime)
                        // The last evidence holds through the settle window.
                        if (evidence.size > 1) evidence.removeFirst() else evidence.first()
                    },
                    modelReload = ModelReload.Allowed { IdeLifecycleResult.Synced(target) },
                    operation = operation,
                )
                .await()
        assertEquals(IdeLifecycleResult.Opened(target), result)
        assertEquals(listOf(0L, 0L, 100L, 200L, 300L), observedAt)
    }

    @Test
    fun `an input that the reload wrote itself does not ask for a second reload`() = runTest {
        val demands = mutableListOf<ModelInputDemand>()
        val result =
            IdeLifecycleReadiness(
                    isDisposed = { false },
                    target = target,
                    observe = { demand ->
                        demands += demand
                        if (demand == ModelInputDemand.Latest) missing() else facts.ready()
                    },
                    modelReload = ModelReload.Allowed { IdeLifecycleResult.Synced(target) },
                    operation = operation(1000),
                )
                .await()
        assertEquals(IdeLifecycleResult.Opened(target), result)
        assertEquals(ModelInputDemand.Latest, demands.first())
        assertEquals(setOf(ModelInputDemand.LastImport), demands.drop(1).toSet())
    }

    @Test
    fun `a reload that only observed an earlier import of the IDE is followed by one of Kast`() = runTest {
        var reloads = 0
        val result =
            IdeLifecycleReadiness(
                    isDisposed = { false },
                    target = target,
                    observe = { if (reloads < 2) missing() else facts.ready() },
                    modelReload =
                        ModelReload.Allowed {
                            if (++reloads == 1) IdeLifecycleResult.Blocked(IdeLifecycleFailure.MODEL_RELOAD_REQUIRED)
                            else IdeLifecycleResult.Synced(target)
                        },
                    operation = operation(1000),
                )
                .await()
        assertEquals(IdeLifecycleResult.Opened(target), result)
        assertEquals(2, reloads)
    }

    private fun indexing() =
        WorkspaceCapabilityReadiness.Pending(
            facts.identity,
            WorkspaceReadinessReason.INDEXING,
            WorkspaceReadinessNextAction.OBSERVE_AGAIN,
        )

    private fun kotlinx.coroutines.test.TestScope.operation(limitMillis: Long?) =
        (NativeWorkspacePreparation.admit("parent", limitMillis, { testScheduler.currentTime * NANOS_PER_MILLI })
                as Refinement.Refined)
            .value

    private suspend fun kotlinx.coroutines.test.TestScope.await(
        operation: NativeWorkspacePreparation,
        observe: () -> WorkspaceCapabilityReadiness,
    ) =
        IdeLifecycleReadiness(
                isDisposed = { false },
                target = target,
                observe = { observe() },
                modelReload = ModelReload.Allowed { error("Readiness cannot select a reload") },
                operation = operation,
            )
            .await()

    @Test
    fun `steady Ready completes preparation after the settle window`() = runTest {
        val result = await(operation(1000)) { facts.ready() }
        assertEquals(IdeLifecycleResult.Opened(target), result)
        assertEquals(200, testScheduler.currentTime)
    }

    @Test
    fun `a Ready sample between two indexing cycles does not complete preparation`() = runTest {
        val result =
            await(operation(1000)) {
                if (testScheduler.currentTime == 100L) indexing() else facts.ready()
            }
        assertEquals(IdeLifecycleResult.Opened(target), result)
        // Ready at 0 is discarded by indexing at 100; Ready from 200 settles at 400.
        assertEquals(400, testScheduler.currentTime)
    }

    @Test
    fun `an allowance that ends inside the settle window rejects without manufactured Ready`() = runTest {
        val result = await(operation(150)) { facts.ready() } as IdeLifecycleResult.Blocked
        assertEquals(IdeLifecycleFailure.DEADLINE_EXCEEDED, result.reason)
        assertEquals(150, testScheduler.currentTime)
    }

    @Test
    fun `indexing consumes parent allowance without a competing reload`() = runTest {
        val observations = mutableListOf<NativePreparationObservation>()
        val operation =
            (NativeWorkspacePreparation.admit(
                    requestId = "parent",
                    allowanceMillis = 1000,
                    nanoTime = { testScheduler.currentTime * NANOS_PER_MILLI },
                    observe = observations::add,
                ) as Refinement.Refined)
                .value
        delay(700)
        var reloads = 0
        val result =
            IdeLifecycleReadiness(
                    isDisposed = { false },
                    target = target,
                    observe = {
                        WorkspaceCapabilityReadiness.Pending(
                            facts.identity,
                            WorkspaceReadinessReason.INDEXING,
                            WorkspaceReadinessNextAction.OBSERVE_AGAIN,
                        )
                    },
                    modelReload =
                        ModelReload.Allowed {
                            reloads++
                            error("Indexing must not trigger an import")
                        },
                    operation = operation,
                )
                .await() as IdeLifecycleResult.Blocked
        assertEquals(IdeLifecycleFailure.DEADLINE_EXCEEDED, result.reason)
        assertEquals(1000, testScheduler.currentTime)
        assertEquals(0, reloads)
        val waits = observations.filter { it.outcome == NativePreparationOutcome.WAIT_CHANGED }
        assertEquals(
            listOf(WorkspaceInspectionReadinessReason.INDEXING),
            waits.map { it.preparation.waitingFor },
        )
        val finished = operation.finish(result) as IdeLifecycleResult.Blocked
        assertEquals(WorkspaceInspectionReadinessReason.INDEXING, finished.preparation?.waitingFor)
    }

    @Test
    fun `a second model obligation ends preparation without another reload or manufactured Ready`() = runTest {
        val operation =
            (NativeWorkspacePreparation.admit("parent", 1000, { testScheduler.currentTime * NANOS_PER_MILLI })
                    as Refinement.Refined)
                .value
        var reloads = 0
        val result =
            IdeLifecycleReadiness(
                    isDisposed = { false },
                    target = target,
                    observe = { missing() },
                    modelReload =
                        ModelReload.Allowed {
                            reloads++
                            IdeLifecycleResult.Synced(target)
                        },
                    operation = operation,
                )
                .await() as IdeLifecycleResult.Blocked
        assertEquals(IdeLifecycleFailure.MODEL_RELOAD_REQUIRED, result.reason)
        assertEquals(1, reloads)
    }
}

private const val NANOS_PER_MILLI = 1_000_000L
