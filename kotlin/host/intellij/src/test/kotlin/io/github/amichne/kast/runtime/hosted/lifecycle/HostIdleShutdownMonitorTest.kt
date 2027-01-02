package io.github.amichne.kast.runtime.hosted.lifecycle

import io.github.amichne.kast.distribution.contract.HostExitIndexState
import io.github.amichne.kast.distribution.contract.HostExitReason
import io.github.amichne.kast.distribution.contract.HostExitRecord
import io.github.amichne.kast.distribution.contract.configuration.HostIdleShutdown
import io.github.amichne.kast.kernel.Refinement
import io.github.amichne.kast.protocol.contract.IdeHostBuildIdentity
import io.github.amichne.kast.protocol.contract.IdeHostRuntimeIdentity
import io.github.amichne.kast.protocol.contract.IdeLifecycleFailure
import java.nio.file.Files
import java.nio.file.Path
import kotlinx.serialization.json.Json
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertInstanceOf
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir

class HostIdleShutdownMonitorTest {
    @TempDir lateinit var state: Path

    private val identity =
        IdeHostRuntimeIdentity(
            "/idea",
            "/profile",
            42,
            100,
            "host",
            IdeHostBuildIdentity("1.2.3", "a".repeat(40), "b".repeat(40)),
        )

    private val limit = (HostIdleShutdown.parseSetting("5") as Refinement.Refined).value as HostIdleShutdown.After
    private val limitNanos = 5 * 60_000_000_000L

    private val cases = mutableListOf<Case>()

    /** Every case must consume its whole script and make no inspection beyond it. */
    @AfterEach
    fun scriptsWereConsumedExactly() {
        for (case in cases) {
            assertEquals(0, case.excessInspections, "unexpected settlement inspections")
            assertEquals(emptyList<HostNativeSettlement>(), case.remaining(), "unconsumed settlement observations")
        }
    }

    /**
     * Each settlement inspection consumes exactly one scripted observation, in order. An inspection beyond the script
     * is recorded and fails the case even if the product catches the exception.
     */
    private inner class Case(vararg script: HostNativeSettlement) {
        private val natives = ArrayDeque(script.toList())
        var excessInspections = 0
            private set

        init {
            cases += this
        }

        fun remaining(): List<HostNativeSettlement> = natives.toList()

        /** Replaces the script only after the previous one was fully consumed. */
        fun native(vararg next: HostNativeSettlement) {
            assertEquals(emptyList<HostNativeSettlement>(), remaining(), "unconsumed settlement observations")
            natives.addAll(next)
        }

        private fun inspect(): HostNativeSettlement =
            natives.removeFirstOrNull()
                ?: run {
                    excessInspections++
                    throw AssertionError("unexpected settlement inspection")
                }

        var now = 0L
        var nativeWork = false
        var exits = 0
        val observations = mutableListOf<HostIdleObservation>()
        val records = mutableListOf<HostExitRecordOutcome>()
        val admission = HostedApplicationAdmission { now }
        val monitor =
            HostIdleShutdownMonitor(
                policy = limit,
                admission = admission,
                settlement = HostedApplicationSettlement(admission, identity, ::inspect) { false },
                host = "host",
                nativeWorkObserved = { nativeWork },
                evidence = HostExitRecords(state, "host", { false }) { records += it.outcome },
                requestExit = { exits++ },
                observe = { observations += it },
            )

        fun outcomes() = observations.map { it.outcome }

        fun recorded(): HostExitRecord? =
            state.resolve("host-exit.json").let {
                if (Files.exists(it)) Json.decodeFromString(HostExitRecord.serializer(), Files.readString(it)) else null
            }
    }

    @Test
    fun `an idle Host requests exit once, only after the full limit`() {
        val case = Case(HostNativeSettlement.Settled, HostNativeSettlement.Settled, HostNativeSettlement.Settled)
        case.now = limitNanos - 1
        case.monitor.tick()
        assertEquals(0, case.exits)
        assertEquals(null, case.recorded())
        case.now = limitNanos
        case.monitor.tick()
        assertEquals(1, case.exits)
        assertEquals(HostExitRecord(HostExitReason.IDLE, HostExitIndexState.SMART, "host"), case.recorded())
        assertEquals(listOf(HostIdleObservation(HostIdleOutcome.EXIT_REQUESTED, null, 5)), case.observations)
        assertEquals(HostedApplicationAdmission.Admission.Fenced, case.admission.enter())
    }

    @Test
    fun `observed import or indexing keeps the Host running and restarts the clock`() {
        val case = Case()
        case.now = limitNanos * 3
        case.nativeWork = true
        case.monitor.tick()
        case.nativeWork = false
        case.now = limitNanos * 4 - 1
        case.monitor.tick()
        assertEquals(0, case.exits)
        assertEquals(emptyList<HostIdleObservation>(), case.observations)
        assertInstanceOf(HostedApplicationAdmission.Admission.Admitted::class.java, case.admission.enter())
    }

    @Test
    fun `an admitted request blocks the decision until it completes`() {
        val case = Case(HostNativeSettlement.Settled, HostNativeSettlement.Settled, HostNativeSettlement.Settled)
        val lease = (case.admission.enter() as HostedApplicationAdmission.Admission.Admitted).lease
        case.now = limitNanos * 10
        case.monitor.tick()
        assertEquals(0, case.exits)
        lease.close()
        case.monitor.tick()
        assertEquals(0, case.exits)
        case.now += limitNanos
        case.monitor.tick()
        assertEquals(1, case.exits)
    }

    @Test
    fun `busy native work found during settlement reopens admission without exiting`() {
        val case = Case(HostNativeSettlement.Settled, HostNativeSettlement.Busy, HostNativeSettlement.Busy)
        case.now = limitNanos
        case.monitor.tick()
        assertEquals(0, case.exits)
        assertEquals(listOf(HostIdleOutcome.BUSY), case.outcomes())
        assertEquals(null, case.recorded())
        assertInstanceOf(HostedApplicationAdmission.Admission.Admitted::class.java, case.admission.enter())
    }

    @Test
    fun `unresolved mutation evidence keeps the Host running and retries only after another full limit`() {
        val case = Case(HostNativeSettlement.UnresolvedMutation)
        case.now = limitNanos
        case.monitor.tick()
        case.now = limitNanos * 2 - 1
        case.monitor.tick()
        assertEquals(0, case.exits)
        assertEquals(
            listOf(
                HostIdleObservation(
                    HostIdleOutcome.MUTATION_RECOVERY_REQUIRED,
                    IdeLifecycleFailure.MUTATION_RECOVERY_REQUIRED,
                    5,
                )
            ),
            case.observations,
        )
        assertInstanceOf(HostedApplicationAdmission.Admission.Admitted::class.java, case.admission.enter())
    }

    @Test
    fun `unresolved mutation evidence found under the fence reopens admission for the restore`() {
        val case = Case(HostNativeSettlement.Settled, HostNativeSettlement.UnresolvedMutation)
        case.now = limitNanos
        case.monitor.tick()
        assertEquals(listOf(HostIdleOutcome.MUTATION_RECOVERY_REQUIRED), case.outcomes())
        val restore =
            assertInstanceOf(HostedApplicationAdmission.Admission.Admitted::class.java, case.admission.enter())
        restore.lease.close()
        case.native(HostNativeSettlement.Settled, HostNativeSettlement.Settled, HostNativeSettlement.Settled)
        case.now = limitNanos * 2 - 1
        case.monitor.tick()
        assertEquals(0, case.exits)
        case.now = limitNanos * 2
        case.monitor.tick()
        assertEquals(1, case.exits)
    }

    @Test
    fun `native work that starts before the stop reopens admission at once`() {
        val case =
            Case(
                HostNativeSettlement.Settled,
                HostNativeSettlement.Settled,
                HostNativeSettlement.Busy,
                HostNativeSettlement.Busy,
            )
        case.now = limitNanos
        case.monitor.tick()
        assertEquals(listOf(HostIdleOutcome.REJECTED), case.outcomes())
        assertEquals(0, case.exits)
        assertEquals(null, case.recorded())
        assertInstanceOf(HostedApplicationAdmission.Admission.Admitted::class.java, case.admission.enter())
    }

    @Test
    fun `a refused reopening is retried until the Host can exit after another full limit`() {
        val case =
            Case(
                // First attempt: idle precheck, settlement, stop refused, reopening refused.
                HostNativeSettlement.Settled,
                HostNativeSettlement.Settled,
                HostNativeSettlement.UnresolvedMutation,
                HostNativeSettlement.UnresolvedMutation,
                // Retried reopening succeeds.
                HostNativeSettlement.Settled,
                // After another full limit: idle precheck, settlement, stop.
                HostNativeSettlement.Settled,
                HostNativeSettlement.Settled,
                HostNativeSettlement.Settled,
            )
        case.now = limitNanos
        case.monitor.tick()
        assertEquals(HostedApplicationAdmission.Admission.Fenced, case.admission.enter())
        case.now = limitNanos + 1
        case.monitor.tick()
        assertInstanceOf(HostedApplicationAdmission.Admission.Admitted::class.java, case.admission.enter())
            .lease
            .close()
        case.now = limitNanos * 2
        case.monitor.tick()
        assertEquals(0, case.exits)
        case.now = limitNanos * 2 + 1
        case.monitor.tick()
        assertEquals(1, case.exits)
        assertEquals(listOf(HostIdleOutcome.REJECTED, HostIdleOutcome.EXIT_REQUESTED), case.outcomes())
    }

    @Test
    fun `a vetoed exit reopens admission on the next tick and restarts the clock`() {
        // Exit, veto reopening, then a second exit after another full limit.
        val case =
            Case(
                HostNativeSettlement.Settled,
                HostNativeSettlement.Settled,
                HostNativeSettlement.Settled,
                HostNativeSettlement.Settled,
                HostNativeSettlement.Settled,
                HostNativeSettlement.Settled,
                HostNativeSettlement.Settled,
            )
        case.now = limitNanos
        case.monitor.tick()
        case.now = limitNanos + 1
        case.monitor.tick()
        assertEquals(listOf(HostIdleOutcome.EXIT_REQUESTED, HostIdleOutcome.VETOED), case.outcomes())
        assertEquals(null, case.recorded())
        assertEquals(listOf(HostExitRecordOutcome.WRITTEN, HostExitRecordOutcome.REMOVED), case.records)
        assertInstanceOf(HostedApplicationAdmission.Admission.Admitted::class.java, case.admission.enter())
            .lease
            .close()
        case.now = limitNanos * 2
        case.monitor.tick()
        assertEquals(1, case.exits)
        case.now = limitNanos * 2 + 1
        case.monitor.tick()
        assertEquals(2, case.exits)
    }
}
