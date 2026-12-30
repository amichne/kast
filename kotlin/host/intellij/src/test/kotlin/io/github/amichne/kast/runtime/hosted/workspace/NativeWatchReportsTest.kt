package io.github.amichne.kast.runtime.hosted.workspace

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test

class NativeWatchReportsTest {
    private val first = NativeWatchReport.Changed("/w/First.kt")
    private val second = NativeWatchReport.Changed("/w/Second.kt")
    private val third = NativeWatchReport.Changed("/w/Third.kt")

    @Test
    fun `a report waits until a refresh that applied it completes`() {
        val reports = NativeWatchReports()
        reports.record(first)
        val failed = reports.pending()
        assertEquals(listOf(first), failed.reports)
        // The refresh of the first batch failed, so the next one applies the report again.
        val next = reports.pending()
        assertEquals(listOf(first), next.reports)
        reports.settle(next)
        assertEquals(emptyList<NativeWatchReport>(), reports.pending().reports)
    }

    @Test
    fun `a report that comes during a refresh waits for the next one`() {
        val reports = NativeWatchReports()
        reports.record(first)
        reports.record(second)
        val batch = reports.pending()
        reports.record(first)
        reports.record(third)
        reports.settle(batch)
        assertEquals(setOf(first, third), reports.pending().reports.toSet())
    }

    @Test
    fun `more reports than the capacity become one report of everything`() {
        val reports = NativeWatchReports(capacity = 2)
        reports.record(first)
        reports.record(second)
        reports.record(first)
        val batch = reports.pending()
        assertEquals(setOf(first, second), batch.reports.toSet())
        reports.record(third)
        assertEquals(listOf(NativeWatchReport.Everything), reports.pending().reports)
        reports.settle(batch)
        assertEquals(listOf(NativeWatchReport.Everything), reports.pending().reports)
        reports.record(first)
        assertEquals(listOf(NativeWatchReport.Everything, first), reports.pending().reports)
    }
}
