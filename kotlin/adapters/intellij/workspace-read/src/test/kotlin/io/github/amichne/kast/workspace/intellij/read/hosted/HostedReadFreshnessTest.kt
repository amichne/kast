@file:OptIn(kotlinx.coroutines.ExperimentalCoroutinesApi::class)

package io.github.amichne.kast.workspace.intellij.read.hosted

import io.github.amichne.kast.kernel.Refinement
import io.github.amichne.kast.workspace.contract.CanonicalWorkspaceRoot
import io.github.amichne.kast.workspace.contract.ImportedWorkspaceModelState
import io.github.amichne.kast.workspace.contract.LiveReadAuthorityFixture
import io.github.amichne.kast.workspace.contract.SemanticReadValidation
import io.github.amichne.kast.workspace.contract.VfsPassiveReadAdmissionFailure
import io.github.amichne.kast.workspace.contract.VfsPassiveReadUnavailableCause
import io.github.amichne.kast.workspace.contract.WorkspaceSearchScopeModel
import io.github.amichne.kast.workspace.contract.WorkspaceSearchScopeModelCompilation
import io.github.amichne.kast.workspace.intellij.read.IntellijSemanticSourceFileAdmission
import java.nio.file.Path
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.async
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.withTimeout
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertThrows
import org.junit.jupiter.api.Test

/** Overlapping reads that check their freshness while an edit runs. The write and the clock are explicit. */
class HostedReadFreshnessTest {
    private val root = (CanonicalWorkspaceRoot.fromCanonicalPath(Path.of("/workspace")) as Refinement.Refined).value
    private val preempted: Refinement<Unit, HostedQueryFailure> =
        Refinement.Rejected(
            HostedQueryFailure.Freshness(
                VfsPassiveReadAdmissionFailure.Unavailable(VfsPassiveReadUnavailableCause.ReadPreempted)
            )
        )
    private val current: Refinement<Unit, HostedQueryFailure> = Refinement.Refined(Unit)

    @Test
    fun `parallel reads interrupted by a pending write wait for it and publish complete evidence`() = runTest {
        var observed = current
        val reads = overlappingReads { observed }
        observed = preempted
        reads.release.complete(Unit)
        runCurrent()
        assertFalse(reads.results.any { it.isCompleted }, "An interrupted check is not evidence of an edit")
        observed = current
        advanceTimeBy(1_000)
        runCurrent()
        reads.results.forEach { read ->
            assertEquals(
                HostedExecution.Completed(
                    HostedSemanticRead.Resolved(SemanticReadValidation.CURRENT),
                    HostedQueryStage.RESULT_DETACHED,
                ),
                (read.await() as HostedExecution.Completed).withoutBudget(),
            )
        }
        reads.close()
    }

    @Test
    fun `parallel reads that observed a state change publish its reason and no evidence`() = runTest {
        for (cause in listOf(VfsPassiveReadAdmissionFailure.Moved, VfsPassiveReadAdmissionFailure.DumbMode)) {
            val failure = HostedQueryFailure.Freshness(cause)
            var observed = current
            val reads = overlappingReads { observed }
            observed = Refinement.Rejected(failure)
            reads.release.complete(Unit)
            runCurrent()
            // The state recovers before the final check, but the evaluation has already dropped evidence.
            observed = current
            reads.evaluated.complete(Unit)
            reads.results.forEach { read ->
                assertEquals(
                    HostedExecution.Completed(
                        HostedSemanticRead.Rejected(failure),
                        HostedQueryStage.CONTENT_REVALIDATION,
                    ),
                    (read.await() as HostedExecution.Completed).withoutBudget(),
                )
            }
            reads.close()
        }
    }

    @Test
    fun `a write that never ends leaves the check to the enclosing deadline`() {
        assertThrows(TimeoutCancellationException::class.java) {
            runTest {
                withTimeout(50) {
                    val _ = HostedReadFreshness({ current }, { preempted }).current()
                }
            }
        }
    }

    private class Reads(
        val results: List<kotlinx.coroutines.Deferred<HostedExecution<HostedSemanticRead<SemanticReadValidation>>>>,
        val release: CompletableDeferred<Unit>,
        val evaluated: CompletableDeferred<Unit>,
        private val executor: HostedQueryExecutor,
    ) {
        suspend fun close() {
            executor.retire()
            executor.drain()
        }
    }

    private fun TestScope.overlappingReads(observe: () -> Refinement<Unit, HostedQueryFailure>): Reads {
        val executor = HostedQueryExecutor(backgroundScope, { testScheduler.currentTime * 1_000_000 })
        val release = CompletableDeferred<Unit>()
        val evaluated = CompletableDeferred<Unit>()
        var entered = 0
        val reads =
            List(2) {
                async {
                    executor.execute(executor.endpoint) { progress ->
                        val freshness = HostedReadFreshness({ observe() }, { observe() })
                        runHostedReadTransaction(progress, freshness.current) { allowance ->
                            val context = context(allowance, freshness)
                            entered++
                            release.await()
                            context.validation.validate(context.authority).also {
                                if (it != SemanticReadValidation.CURRENT) evaluated.await()
                            }
                        }
                    }
                }
            }
        runCurrent()
        assertEquals(2, entered, "Both reads must overlap")
        return Reads(reads, release, evaluated, executor)
    }

    private fun context(allowance: HostedSemanticTimeAllowance, freshness: HostedReadFreshness) =
        HostedSemanticReadContext(
            authority = LiveReadAuthorityFixture.create(root),
            model =
                (WorkspaceSearchScopeModel.compile(root, ImportedWorkspaceModelState.COMPLETE, emptyList())
                        as WorkspaceSearchScopeModelCompilation.Compiled)
                    .model,
            sourceFiles = IntellijSemanticSourceFileAdmission { _, _, _ -> error("No source is read") },
            vacantRoots = emptyList(),
            timeAllowance = allowance,
            freshness = freshness,
        )

    private fun <Value> HostedExecution.Completed<Value>.withoutBudget() = HostedExecution.Completed(value, stage)
}
