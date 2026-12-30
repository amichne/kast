package io.github.amichne.kast.runtime.hosted.workspace

import org.junit.jupiter.api.Assertions.assertAll
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.assertInstanceOf

class WorkspaceRefreshIncrementalQueueTest {
    @Test
    fun `a read completes only after a refresh that started after the read arrived`() {
        val port = WorkspaceRefreshTestPort()
        val service = WorkspaceRefreshService(port, { 0L })
        val first = mutableListOf<WorkspaceRefreshStatus>()
        val later = List(3) { mutableListOf<WorkspaceRefreshStatus>() }
        val _ = service.refreshForRead(first::add)
        // The active refresh can already have compared the file that changed before these reads.
        for (outcomes in later) {
            val _ = service.refreshForRead(outcomes::add)
        }
        assertEquals(1, port.incrementalEffects)
        port.finish(WorkspaceRefreshEffectResult.SUCCEEDED)
        assertEquals(listOf(WorkspaceRefreshStatus.Complete), first)
        assertEquals(List(3) { emptyList<WorkspaceRefreshStatus>() }, later)
        assertEquals(2, port.incrementalEffects)
        port.finish(WorkspaceRefreshEffectResult.SUCCEEDED)
        assertEquals(List(3) { listOf(WorkspaceRefreshStatus.Complete) }, later)
        assertEquals(2, port.incrementalEffects)
        assertEquals(false, service.hasWork())
    }

    @Test
    fun `read after a cancelled sole waiter starts its refresh when the retained attempt settles`() {
        for (capacity in listOf(1, 4)) verifyFollowUp(capacity, expired = false)
    }

    @Test
    fun `read after an expired sole waiter starts its refresh when the retained attempt settles`() {
        for (capacity in listOf(1, 4)) verifyFollowUp(capacity, expired = true)
    }

    private fun verifyFollowUp(capacity: Int, expired: Boolean) {
        val port = WorkspaceRefreshTestPort()
        var now = 0L
        val service = WorkspaceRefreshService(port, nanoTime = { now }, pendingTimeoutNanos = 10, capacity = capacity)
        val first = mutableListOf<WorkspaceRefreshStatus>()
        val next = mutableListOf<WorkspaceRefreshStatus>()
        val cancel = service.refreshForRead(first::add)
        val originalCallback = port.callbacks.first()
        val original = assertInstanceOf<WorkspaceRefreshInspection.Running>(service.inspection())
        if (expired) now = 10 else cancel()
        val _ = service.refreshForRead(next::add)
        val waiting = assertInstanceOf<WorkspaceRefreshInspection.Running>(service.inspection())
        port.finish(WorkspaceRefreshEffectResult.SUCCEEDED)
        val followUp = assertInstanceOf<WorkspaceRefreshInspection.Running>(service.inspection())
        originalCallback(WorkspaceRefreshEffectResult.SUCCEEDED)
        val beforeSettlement = next.toList()
        port.finish(WorkspaceRefreshEffectResult.SUCCEEDED)
        val expectedFailure =
            if (expired) WorkspaceRefreshFailure.DEADLINE_EXCEEDED else WorkspaceRefreshFailure.CANCELLED
        assertAll(
            { assertEquals(listOf(WorkspaceRefreshStatus.Failed(expectedFailure)), first) },
            { assertEquals(original.active.id, waiting.active.id) },
            { assertEquals(listOf(followUp.active.id), waiting.queued.map { it.id }) },
            { assertEquals(emptyList<WorkspaceRefreshStatus>(), beforeSettlement) },
            { assertEquals(2, port.incrementalEffects) },
            { assertEquals(listOf(WorkspaceRefreshStatus.Complete), next) },
            { assertFalse(service.hasWork()) },
        )
    }

    @Test
    fun `actual incremental settlement permits a fresh attempt and stale callback cannot release it`() {
        for (result in listOf(WorkspaceRefreshEffectResult.SUCCEEDED, WorkspaceRefreshEffectResult.FAILED)) {
            val port = WorkspaceRefreshTestPort()
            val service = WorkspaceRefreshService(port, { 0L })
            val _ = service.refreshForRead {}
            val originalCallback = port.callbacks.first()
            port.finish(result)
            val next = mutableListOf<WorkspaceRefreshStatus>()
            val _ = service.refreshForRead(next::add)
            assertEquals(2, port.incrementalEffects)
            originalCallback(WorkspaceRefreshEffectResult.SUCCEEDED)
            assertEquals(emptyList<WorkspaceRefreshStatus>(), next)
            port.finish(WorkspaceRefreshEffectResult.SUCCEEDED)
            assertEquals(listOf(WorkspaceRefreshStatus.Complete), next)
            assertFalse(service.hasWork())
        }
    }

    @Test
    fun `bounded incremental prefixes give each read a refresh that starts after it`() {
        forEachBoundedPrefix(listOf("read", "cancel", "expire", "settle", "stale"), 4) { prefix ->
            val case = IncrementalPrefixCase()
            prefix.forEach { event ->
                case.accept(event)
                case.assertInvariant(prefix)
            }
        }
    }
}

/** Expected starts and waiter outcomes derive from demand and observed callbacks, independently of owner entries. */
private class IncrementalPrefixCase {
    private val port = WorkspaceRefreshTestPort()
    private var now = 0L
    private val service = WorkspaceRefreshService(port, nanoTime = { now }, pendingTimeoutNanos = 10, capacity = 4)
    private val cancellations = mutableListOf<() -> Unit>()
    private val started = mutableListOf<Long>()
    private val expected = mutableListOf<WorkspaceRefreshStatus?>()
    private val actual = mutableListOf<MutableList<WorkspaceRefreshStatus>>()
    private val settledCallbacks = mutableListOf<(WorkspaceRefreshEffectResult) -> Unit>()
    private val queued = mutableSetOf<Int>()
    private var active = false
    private var starts = 0

    fun accept(event: String) {
        when (event) {
            "read" -> read()
            "cancel" -> cancel()
            "expire" -> {
                now += 10
                expected.indices
                    .filter { expected[it] == null && now - started[it] >= 10 }
                    .forEach {
                        expected[it] = WorkspaceRefreshStatus.Failed(WorkspaceRefreshFailure.DEADLINE_EXCEEDED)
                    }
            }
            "settle" -> settle()
            "stale" -> settledCallbacks.lastOrNull()?.invoke(WorkspaceRefreshEffectResult.SUCCEEDED)
        }
        val _ = service.inspection()
    }

    private fun read() {
        if (active) queued += expected.size
        else {
            starts++
            active = true
        }
        expected += null
        started += now
        val outcomes = mutableListOf<WorkspaceRefreshStatus>()
        actual += outcomes
        cancellations += service.refreshForRead(outcomes::add)
    }

    private fun cancel() {
        val index = expected.lastIndex
        if (index < 0) return
        if (expected[index] == null) expected[index] = WorkspaceRefreshStatus.Failed(WorkspaceRefreshFailure.CANCELLED)
        cancellations[index]()
    }

    private fun settle() {
        if (!active) return
        val callback = port.callbacks.removeFirst()
        settledCallbacks += callback
        expected.indices
            .filter { expected[it] == null && it !in queued }
            .forEach { expected[it] = WorkspaceRefreshStatus.Complete }
        active = queued.any { expected[it] == null }
        if (active) starts++
        queued.clear()
        callback(WorkspaceRefreshEffectResult.SUCCEEDED)
    }

    fun assertInvariant(prefix: List<String>) {
        assertEquals(starts, port.incrementalEffects, prefix.toString())
        expected.indices.forEach { index ->
            assertEquals(listOfNotNull(expected[index]), actual[index], "$prefix waiter=$index")
        }
        assertEquals(active, service.hasWork(), prefix.toString())
    }
}
