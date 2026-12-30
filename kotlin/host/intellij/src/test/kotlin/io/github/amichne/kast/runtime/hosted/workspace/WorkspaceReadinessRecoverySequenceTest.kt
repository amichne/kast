package io.github.amichne.kast.runtime.hosted.workspace

import io.github.amichne.kast.kernel.Refinement
import io.github.amichne.kast.protocol.contract.WorkspaceRefreshEffect
import io.github.amichne.kast.runtime.hosted.HostedGradleRevision
import io.github.amichne.kast.workspace.contract.CanonicalWorkspaceRoot
import io.github.amichne.kast.workspace.contract.WorkspaceCapabilityReadiness
import io.github.amichne.kast.workspace.contract.WorkspaceEpochValidation
import io.github.amichne.kast.workspace.contract.WorkspaceReadinessFixture
import io.github.amichne.kast.workspace.contract.WorkspaceReadinessNextAction
import io.github.amichne.kast.workspace.contract.WorkspaceReadinessReason
import io.github.amichne.kast.workspace.contract.validateWorkspaceEpoch
import java.nio.file.Path
import kotlinx.coroutines.test.runTest
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertInstanceOf
import org.junit.jupiter.api.Assertions.assertSame
import org.junit.jupiter.api.Test

/** Synthetic native observations exercise the real owners and rules; this does not assert incident causality. */
class WorkspaceReadinessRecoverySequenceTest {
    @Test
    fun `screenshot sequence recovers a fresh read without discarding imported M1`() = runTest {
        val port = Port()
        val service = WorkspaceRefreshService(port, { testScheduler.currentTime * 1_000_000 })
        val m0 = assertInstanceOf(WorkspaceCapabilityReadiness.Ready::class.java, port.readiness())

        // A model-relevant change requires an authorized import; retained M0 is still historical evidence.
        port.modelChanged()
        assertSame(WorkspaceEpochValidation.Stale, validateWorkspaceEpoch(m0.epoch, port.currentEpoch()))
        assertEquals(
            WorkspaceRefreshStatus.Pending(WorkspaceRefreshStage.EFFECT),
            service.submit(id(), WorkspaceRefreshEffect.GRADLE_MODEL_RELOAD),
        )
        assertEquals(listOf(WorkspaceRefreshEffect.GRADLE_MODEL_RELOAD), port.effects)
        assertSame(WorkspaceEpochValidation.Stale, validateWorkspaceEpoch(m0.epoch, port.currentEpoch()))

        port.importAppliedAndSettled()
        assertSame(WorkspaceRefreshStatus.Complete, service.status(id()))
        val m1 = assertInstanceOf(WorkspaceCapabilityReadiness.Ready::class.java, port.readiness())
        assertInstanceOf(
            WorkspaceEpochValidation.Current::class.java,
            validateWorkspaceEpoch(m1.epoch, port.currentEpoch()),
        )

        // Observation remains reachable independently of the refresh lane.
        assertSame(WorkspaceRefreshStatus.Complete, service.status(id()))
        assertInstanceOf(WorkspaceCapabilityReadiness.Ready::class.java, port.readiness())
        assertInstanceOf(
            WorkspaceEpochValidation.Current::class.java,
            validateWorkspaceEpoch(m1.epoch, port.currentEpoch()),
        )
        assertSame(
            WorkspaceEpochValidation.Stale,
            validateWorkspaceEpoch(m0.epoch, port.currentEpoch()),
        )

        assertEquals(listOf(WorkspaceRefreshEffect.GRADLE_MODEL_RELOAD), port.effects)
    }

    @Test
    fun `refresh callback alone cannot publish a newly imported preparation observation`() {
        val port = Port()
        val service = WorkspaceRefreshService(port)
        port.modelChanged()
        val _ = service.submit(id(), WorkspaceRefreshEffect.GRADLE_MODEL_RELOAD)
        port.completeEffect(WorkspaceRefreshEffectResult.SUCCEEDED)
        assertEquals(WorkspaceRefreshStatus.Pending(WorkspaceRefreshStage.ADMISSION), service.status(id()))
        port.ready = true
        assertSame(WorkspaceRefreshStatus.Complete, service.status(id()))
        assertEquals(1, port.effects.size)
    }

    private class Port : WorkspaceRefreshPort {
        val facts =
            WorkspaceReadinessFixture(
                (CanonicalWorkspaceRoot.fromCanonicalPath(Path.of("/workspace")) as Refinement.Refined).value
            )
        val effects = mutableListOf<WorkspaceRefreshEffect>()
        private val callbacks = ArrayDeque<(WorkspaceRefreshEffectResult) -> Unit>()
        var ready = true

        override fun start(effect: WorkspaceRefreshEffect, complete: (WorkspaceRefreshSettlement) -> Unit) {
            effects += effect
            callbacks += complete
        }

        override fun startIncremental(complete: (WorkspaceRefreshSettlement) -> Unit) =
            start(WorkspaceRefreshEffect.FILE_REFRESH, complete)

        override fun changesSoFar() = HostedGradleRevision().changesSoFar()

        override fun readiness(demand: ModelInputDemand): WorkspaceCapabilityReadiness =
            if (ready) facts.ready()
            else
                WorkspaceCapabilityReadiness.Pending(
                    facts.identity,
                    WorkspaceReadinessReason.NATIVE_WORK,
                    WorkspaceReadinessNextAction.OBSERVE_SETTLEMENT,
                )

        fun currentEpoch() = facts.observe()

        fun modelChanged() {
            ready = false
            val _ = facts.advance()
        }

        fun importAppliedAndSettled() {
            ready = true
            completeEffect(WorkspaceRefreshEffectResult.SUCCEEDED)
        }

        fun completeEffect(result: WorkspaceRefreshEffectResult) = callbacks.removeFirst()(result)
    }

    private fun id() = (WorkspaceRefreshRequestId.parse("screenshot-import") as Refinement.Refined).value
}
