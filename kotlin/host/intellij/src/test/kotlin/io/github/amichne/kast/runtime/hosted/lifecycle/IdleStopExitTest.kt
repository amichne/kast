package io.github.amichne.kast.runtime.hosted.lifecycle

import io.github.amichne.kast.kernel.Refinement
import io.github.amichne.kast.protocol.contract.HostedEndpointFailure
import io.github.amichne.kast.protocol.contract.IdeHostBuildIdentity
import io.github.amichne.kast.protocol.contract.IdeHostRuntimeIdentity
import io.github.amichne.kast.protocol.contract.IdeHostStopRequirement
import io.github.amichne.kast.protocol.contract.IdeLifecycleCommand
import java.nio.file.Path
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir

@OptIn(ExperimentalCoroutinesApi::class)
class IdleStopExitTest {
    @TempDir lateinit var state: Path

    private class Case(scope: CoroutineScope, state: Path) {
        val events = mutableListOf<String>()
        val admission = HostedApplicationAdmission()
        val settlement =
            HostedApplicationSettlement(
                admission = admission,
                identity =
                    IdeHostRuntimeIdentity(
                        ideaHome = "/idea",
                        profile = "/profile",
                        pid = 42,
                        processStartEpochMillis = 100,
                        hostLifetime = "host",
                        buildIdentity = IdeHostBuildIdentity("1.2.3", "a".repeat(40), "b".repeat(40)),
                    ),
                inspect = { HostNativeSettlement.Settled },
                hasPreparation = { false },
            )
        private val evidence = HostExitRecords(state, "host", { false }) { events += it.outcome.name }
        private val exit =
            IdleStopExit(
                scope = scope,
                settlement = settlement,
                evidence = evidence,
                requestExit = { events += "EXIT" },
                observe = { events += it.outcome.name },
            )

        fun stop(transaction: String): LifecycleReply =
            settlement.stopIfIdle(
                IdeLifecycleCommand.StopHost("host", transaction, IdeHostStopRequirement.IDLE),
                { false },
                exit::stopReply,
            )
    }

    @Test
    fun `a Host whose acknowledged exit is vetoed opens admission after the limit`() = runTest {
        val case = Case(backgroundScope, state)
        val _ = case.stop("seed").write { Refinement.Refined(Unit) }
        advanceTimeBy(IdleStopExit.EXIT_LIMIT_MILLIS)
        assertFalse(case.admission.idleFor(0))
        assertEquals(listOf("WRITTEN", "EXIT"), case.events)
        runCurrent()
        assertTrue(case.admission.idleFor(0))
        assertFalse(case.settlement.canUnload())
        assertEquals(listOf("WRITTEN", "EXIT", "REMOVED", "VETOED"), case.events)
    }

    @Test
    fun `a lost acknowledgment reopens at once and never reports a veto`() = runTest {
        val case = Case(backgroundScope, state)
        val _ = case.stop("seed").write { Refinement.Rejected(HostedEndpointFailure.IO_UNAVAILABLE) }
        assertTrue(case.admission.idleFor(0))
        advanceTimeBy(IdleStopExit.EXIT_LIMIT_MILLIS * 2)
        assertEquals(emptyList<String>(), case.events)
    }
}
