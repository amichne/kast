@file:OptIn(kotlinx.coroutines.ExperimentalCoroutinesApi::class)

package io.github.amichne.kast.workspace.intellij.read.hosted

import io.github.amichne.kast.workspace.intellij.read.*
import kotlinx.coroutines.delay
import kotlinx.coroutines.test.runTest
import org.junit.jupiter.api.Assertions.*
import org.junit.jupiter.api.Test

class HostedReadDiagnosticsTest {
    @Test
    fun `native phase entries are bounded and durations survive completion or rejection`() {
        for (outcome in
            listOf(HostedDiagnosticOutcome.Completed, HostedDiagnosticOutcome.Rejected(HostedQueryFailure.CANCELLED))) {
            var now = 0L
            val entries = mutableListOf<HostedNativePhaseEntry>()
            val receipts = mutableListOf<HostedReadDiagnosticReceipt>()
            val diagnostic = HostedReadDiagnostics({ now }, publishPhase = entries::add, publish = receipts::add)
            diagnostic.phase(IntellijReadPhase.DECLARATION_SCAN)
            now = 5L
            diagnostic.phase(IntellijReadPhase.EXACT_REFINEMENT)
            now = 12L
            diagnostic.phase(IntellijReadPhase.DECLARATION_SCAN)
            now = 15L
            diagnostic.finish(outcome)
            diagnostic.phase(IntellijReadPhase.RETENTION)
            diagnostic.finish(outcome)
            assertEquals(
                listOf(IntellijReadPhase.DECLARATION_SCAN, IntellijReadPhase.EXACT_REFINEMENT),
                entries.map { it.phase },
            )
            assertEquals(listOf(0L, 5L), entries.map { it.enteredNanos })
            assertEquals(1, receipts.size)
            assertEquals(
                listOf(
                    HostedNativePhaseDuration(IntellijReadPhase.DECLARATION_SCAN, 8),
                    HostedNativePhaseDuration(IntellijReadPhase.EXACT_REFINEMENT, 7),
                ),
                receipts.single().nativePhaseDurations,
            )
            assertEquals(
                HostedNativePhaseState.Entered(IntellijReadPhase.DECLARATION_SCAN),
                receipts.single().nativePhase,
            )
            assertEquals(outcome, receipts.single().outcome)
        }
    }

    @Test
    fun `semantic evaluation classification survives transaction completion and typed receipt encoding`() =
        kotlinx.coroutines.test.runTest {
            for (expected in
                listOf(
                    HostedEvaluationOutcome.COMPLETE,
                    HostedEvaluationOutcome.PARTIAL,
                    HostedEvaluationOutcome.REJECTED,
                )) {
                val receipts = mutableListOf<HostedReadDiagnosticReceipt>()
                val executor =
                    HostedQueryExecutor(backgroundScope) { limits ->
                        HostedReadDiagnostics(
                            { testScheduler.currentTime * 1_000_000 },
                            limits,
                            publish = receipts::add,
                        )
                    }
                val result =
                    executor.execute(executor.endpoint, outcome = { HostedDiagnosticOutcome.Evaluated(expected) }) {
                        progress ->
                        runHostedReadTransaction(progress, { io.github.amichne.kast.kernel.Refinement.Refined(Unit) }) {
                            7
                        }
                    }
                assertTrue(result is HostedExecution.Completed)
                assertEquals(HostedDiagnosticOutcome.Evaluated(expected), receipts.single().outcome)
                val document =
                    kotlinx.serialization.json.Json.parseToJsonElement(receipts.single().encode())
                        as kotlinx.serialization.json.JsonObject
                assertEquals(kotlinx.serialization.json.JsonPrimitive(17), document.getValue("schemaVersion"))
                val outcome = document.getValue("outcome") as kotlinx.serialization.json.JsonObject
                assertEquals(setOf("type", "outcome"), outcome.keys)
                assertEquals(kotlinx.serialization.json.JsonPrimitive("evaluated"), outcome.getValue("type"))
                assertEquals(kotlinx.serialization.json.JsonPrimitive(expected.name), outcome.getValue("outcome"))
                executor.retire()
                executor.drain()
            }
        }

    @Test
    fun `unexpected failures retain bounded adapter frames without throwable payloads`() {
        val limits =
            (io.github.amichne.kast.kernel.ReadLimits.resolve(
                    mapOf(
                        "KAST_READ_DIAGNOSTIC_FRAMES" to "1",
                        "KAST_READ_DIAGNOSTIC_FAILURES" to "1",
                    )
                ) as io.github.amichne.kast.kernel.Refinement.Refined)
                .value
        val receipts = mutableListOf<HostedReadDiagnosticReceipt>()
        val diagnostic = HostedReadDiagnostics({ 0L }, limits, publish = receipts::add)
        val failure = IllegalStateException("secret source payload")
        failure.stackTrace =
            arrayOf(
                StackTraceElement("io.github.amichne.kast.Adapter", "read", "secret-source.kt", 9),
                StackTraceElement("io.github.amichne.kast.Other", "read", "secret-source.kt", 10),
                StackTraceElement("external.secret.Source", "call", "secret-source.kt", 11),
            )
        diagnostic.unexpected(IntellijReadUnexpectedFailure.capture(IntellijReadStage.RELATION, failure, limits))
        diagnostic.unexpected(IntellijReadUnexpectedFailure.capture(IntellijReadStage.SOURCE, failure, limits))
        diagnostic.finish(
            HostedDiagnosticOutcome.Rejected(HostedQueryFailure.Platform(HostedPlatformFailureCause.RUNTIME))
        )
        val captured = receipts.single().unexpectedFailures.single()
        assertEquals(listOf("io.github.amichne.kast.Adapter.read:9"), captured.adapterFrames)
        assertEquals("java.lang.IllegalStateException", captured.exceptionType)
        assertFalse(captured.toString().contains("secret"))
        assertSame(limits, receipts.single().limits)
    }

    @Test
    fun `configured outer deadline is enforced and rejection is always observed`() = runTest {
        val limits =
            (io.github.amichne.kast.kernel.ReadLimits.resolve(
                    mapOf(
                        "KAST_READ_DIAGNOSTIC_SCOPE_MILLIS" to "10",
                        "KAST_READ_SEMANTIC_MILLIS" to "10",
                        "KAST_READ_HOST_QUERY_MILLIS" to "10",
                    )
                ) as io.github.amichne.kast.kernel.Refinement.Refined)
                .value
        val receipts = mutableListOf<HostedReadDiagnosticReceipt>()
        val executor =
            HostedQueryExecutor(backgroundScope, { testScheduler.currentTime * 1_000_000 }) { policy ->
                HostedReadDiagnostics({ testScheduler.currentTime * 1_000_000 }, policy, publish = receipts::add)
            }
        val result =
            executor.execute(executor.endpoint, limits) {
                delay(11)
                1
            }
        assertEquals(HostedExecution.Rejected(HostedQueryFailure.BUDGET_EXCEEDED), result)
        assertEquals(10_000_000, receipts.single().durationNanos)
        executor.retire()
        executor.drain()
        assertTrue(executor.execute(executor.endpoint, limits) { 2 } is HostedExecution.Rejected)
        assertEquals(2, receipts.size)
    }

    @Test
    fun `default deadline preserves semantic work after model capture and owner recovers`() = runTest {
        val receipts = mutableListOf<HostedReadDiagnosticReceipt>()
        val executor =
            HostedQueryExecutor(backgroundScope) {
                HostedReadDiagnostics({ testScheduler.currentTime * 1_000_000 }, publish = receipts::add)
            }
        var innerCompleted = false
        val result =
            executor.execute(executor.endpoint) { progress ->
                progress.advance(HostedQueryStage.MODEL_CAPTURE)
                delay(600)
                progress.advance(HostedQueryStage.SEMANTIC_READ)
                // Mechanism proof using virtual scheduling; not native reproduction evidence.
                delay(1_800)
                innerCompleted = true
                42
            }
        assertTrue(innerCompleted)
        assertEquals(
            HostedExecution.Completed(42, HostedQueryStage.SEMANTIC_READ),
            result,
        )
        val receipt = receipts.single()
        assertEquals(HostedSemanticEntry.Entered(29_400_000_000), receipt.semanticEntry)
        assertEquals(2_400_000_000, receipt.durationNanos)
        assertEquals(HostedDiagnosticOutcome.Completed, receipt.outcome)
        assertEquals(HostedExecution.Completed(7), executor.execute(executor.endpoint) { 7 })
        assertEquals(HostedDiagnosticOutcome.Completed, receipts.last().outcome)
        executor.retire()
        executor.drain()
    }

    @Test
    fun `admission rejection has no invented semantic entry or successful outcome`() = runTest {
        val receipts = mutableListOf<HostedReadDiagnosticReceipt>()
        val executor =
            HostedQueryExecutor(backgroundScope) {
                HostedReadDiagnostics({ testScheduler.currentTime * 1_000_000 }, publish = receipts::add)
            }
        val _ =
            executor.execute(executor.endpoint) { progress ->
                progress.advance(HostedQueryStage.MODEL_CAPTURE)
                progress.observation.count(IntellijReadCounter.IDEA_MODULES, amount = 259)
                progress.observation.terminated(IntellijReadTermination.SOURCE_ROOT_ADMISSION_LIMIT)
                HostedSemanticRead.Rejected(
                    HostedQueryFailure.NamedSourceScope(NamedGradleSourceScopeFailure.CAPTURE_LIMIT)
                )
            }
        assertEquals(HostedSemanticEntry.NotEntered, receipts.single().semanticEntry)
        assertEquals(
            HostedDiagnosticOutcome.Rejected(
                HostedQueryFailure.NamedSourceScope(NamedGradleSourceScopeFailure.CAPTURE_LIMIT)
            ),
            receipts.single().outcome,
        )
        assertEquals(259, receipts.single().counters.single { it.counter == IntellijReadCounter.IDEA_MODULES }.count)
        executor.retire()
        executor.drain()
    }

    @Test
    fun `source and diagnostic retained owners keep independent snapshots and high water marks`() {
        val receipts = mutableListOf<HostedReadDiagnosticReceipt>()
        val diagnostic = HostedReadDiagnostics({ 0L }, publish = receipts::add)
        fun value(raw: Long) =
            (IntellijReadGaugeValue.parse(raw) as io.github.amichne.kast.kernel.Refinement.Refined).value
        val owners =
            listOf(
                listOf(
                    IntellijReadGauge.SOURCE_RETAINED_BYTES,
                    IntellijReadGauge.SOURCE_RETAINED_BYTES_HIGH_WATER,
                    IntellijReadGauge.SOURCE_RETAINED_ENTRIES,
                ),
                listOf(
                    IntellijReadGauge.DIAGNOSTIC_RETAINED_BYTES,
                    IntellijReadGauge.DIAGNOSTIC_RETAINED_BYTES_HIGH_WATER,
                    IntellijReadGauge.DIAGNOSTIC_RETAINED_ENTRIES,
                ),
            )
        for (gauges in owners) {
            diagnostic.measure(gauges[0], value(80))
            diagnostic.measure(gauges[1], value(80))
            diagnostic.measure(gauges[0], value(20))
            diagnostic.measure(gauges[1], value(20))
            diagnostic.measure(gauges[2], value(2))
        }
        diagnostic.finish(HostedDiagnosticOutcome.Completed)
        assertEquals(
            owners.flatMap {
                listOf(
                    HostedNativeGauge(it[0], value(20)),
                    HostedNativeGauge(it[1], value(80)),
                    HostedNativeGauge(it[2], value(2)),
                )
            },
            receipts.single().gauges,
        )
    }

    @Test
    fun `retention snapshots use latest values and high water uses maximum without summing`() {
        val receipts = mutableListOf<HostedReadDiagnosticReceipt>()
        val diagnostic = HostedReadDiagnostics({ 0L }, publish = receipts::add)
        fun measurement(value: Long) =
            (IntellijReadGaugeValue.parse(value) as io.github.amichne.kast.kernel.Refinement.Refined).value
        diagnostic.measure(IntellijReadGauge.QUERY_RETAINED_BYTES, measurement(80))
        diagnostic.measure(IntellijReadGauge.QUERY_RETAINED_BYTES_HIGH_WATER, measurement(80))
        diagnostic.measure(IntellijReadGauge.QUERY_RETAINED_BYTES, measurement(20))
        diagnostic.measure(IntellijReadGauge.QUERY_RETAINED_BYTES_HIGH_WATER, measurement(20))
        diagnostic.measure(IntellijReadGauge.QUERY_RETAINED_ENTRIES, measurement(2))
        diagnostic.finish(HostedDiagnosticOutcome.Completed)
        diagnostic.measure(IntellijReadGauge.QUERY_RETAINED_BYTES, measurement(99))
        assertEquals(
            listOf(
                HostedNativeGauge(IntellijReadGauge.QUERY_RETAINED_BYTES, measurement(20)),
                HostedNativeGauge(IntellijReadGauge.QUERY_RETAINED_BYTES_HIGH_WATER, measurement(80)),
                HostedNativeGauge(IntellijReadGauge.QUERY_RETAINED_ENTRIES, measurement(2)),
            ),
            receipts.single().gauges,
        )
        val encoded =
            kotlinx.serialization.json.Json.parseToJsonElement(receipts.single().encode())
                as kotlinx.serialization.json.JsonObject
        val gauges = encoded.getValue("gauges") as kotlinx.serialization.json.JsonArray
        assertEquals(3, gauges.size)
        for ((index, expected) in
            listOf(
                    "QUERY_RETAINED_BYTES" to 20L,
                    "QUERY_RETAINED_BYTES_HIGH_WATER" to 80L,
                    "QUERY_RETAINED_ENTRIES" to 2L,
                )
                .withIndex()) {
            val gauge = gauges[index] as kotlinx.serialization.json.JsonObject
            assertEquals(setOf("gauge", "value"), gauge.keys)
            assertEquals(kotlinx.serialization.json.JsonPrimitive(expected.first), gauge.getValue("gauge"))
            assertEquals(kotlinx.serialization.json.JsonPrimitive(expected.second), gauge.getValue("value"))
        }
        assertEquals(
            io.github.amichne.kast.kernel.Refinement.Rejected(IntellijReadGaugeFailure.NEGATIVE_MEASUREMENT),
            IntellijReadGaugeValue.parse(-1),
        )
    }

    @Test
    fun `diagnostics saturate counters deduplicate reasons and publish once`() {
        val receipts = mutableListOf<HostedReadDiagnosticReceipt>()
        val observation = HostedReadDiagnostics({ 0L }, publish = receipts::add)
        repeat(3) {
            observation.count(IntellijReadCounter.NAMES_VISITED, IntellijReadContributor.KOTLIN_CLASS, Int.MAX_VALUE)
            observation.terminated(IntellijReadTermination.NAME_CAP, IntellijReadContributor.KOTLIN_CLASS)
        }
        observation.finish(HostedDiagnosticOutcome.Completed)
        observation.count(IntellijReadCounter.NAMES_VISITED)
        observation.finish(HostedDiagnosticOutcome.Rejected(HostedQueryFailure.CANCELLED))
        assertEquals(
            HostedReadDiagnostics.MAX_COUNT,
            receipts.single().counters.single { it.counter == IntellijReadCounter.NAMES_VISITED }.count,
        )
        assertEquals(
            listOf(HostedNativeTermination(IntellijReadTermination.NAME_CAP, IntellijReadContributor.KOTLIN_CLASS)),
            receipts.single().terminations,
        )
        assertEquals(HostedDiagnosticOutcome.Completed, receipts.single().outcome)
    }
}
