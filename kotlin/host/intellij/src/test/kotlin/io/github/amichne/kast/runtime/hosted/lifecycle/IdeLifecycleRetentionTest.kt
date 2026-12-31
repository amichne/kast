package io.github.amichne.kast.runtime.hosted.lifecycle

import io.github.amichne.kast.protocol.contract.IdeLifecycleCommand
import io.github.amichne.kast.protocol.contract.IdeLifecycleFailure
import io.github.amichne.kast.protocol.contract.IdeLifecycleResult
import io.github.amichne.kast.protocol.contract.IdeLifecycleStage
import io.github.amichne.kast.protocol.contract.IdeProjectTarget
import java.util.UUID
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertInstanceOf
import org.junit.jupiter.api.Test

class IdeLifecycleRetentionTest {
    private val host = UUID(0, 1)
    private val opened = IdeLifecycleResult.Opened(IdeProjectTarget(host.toString(), "project", "/workspace"))

    @Test
    fun `a Host accepts more imports than it keeps`() {
        val state = IdeLifecycleState(host)
        for (number in 1..MORE_THAN_KEPT) state.openAndRead("open-$number")
    }

    @Test
    fun `a running import keeps its place while others finish`() {
        val state = IdeLifecycleState(host)
        val running = assertInstanceOf(LifecycleSubmission.Start::class.java, state.open("slow", "/slow"))
        for (number in 1..MORE_THAN_KEPT) state.openAndRead("open-$number")

        assertEquals(running.pending, state.status(LifecycleRequest("slow")))
        val failed = IdeLifecycleResult.Blocked(IdeLifecycleFailure.IMPORT_FAILED)
        state.complete(LifecycleRequest("slow"), failed)
        assertEquals(failed, state.status(LifecycleRequest("slow")))
    }

    @Test
    fun `running imports are never removed for a new one`() {
        val state = IdeLifecycleState(host, capacity = 2)
        val _ = state.open("one", "/one")
        val _ = state.open("two", "/two")

        assertEquals(capacity, state.open("three", "/three"))
        assertEquals(state.pending("one"), state.status(LifecycleRequest("one")))
        assertEquals(state.pending("two"), state.status(LifecycleRequest("two")))
    }

    @Test
    fun `a result stays until its client reads it or is silent for a minute`() {
        var now = 0L
        val state = IdeLifecycleState(host, capacity = 1, nanoTime = { now })
        val _ = state.open("unread")
        now = HOUR_NANOS
        state.complete(LifecycleRequest("unread"), opened)

        now += MINUTE_NANOS - 1
        assertEquals(capacity, state.open("early"))
        now += 1
        assertInstanceOf(LifecycleSubmission.Start::class.java, state.open("late"))
        assertEquals(
            IdeLifecycleResult.Blocked(IdeLifecycleFailure.UNKNOWN_OPERATION),
            state.status(LifecycleRequest("unread")),
        )
    }

    @Test
    fun `clients that wait for one shared import all get its result`() {
        val state = IdeLifecycleState(host, capacity = 3, nanoTime = { 0L })
        val clients = listOf("first", "second", "third")
        clients.forEach { state.open(it) }
        state.complete(LifecycleRequest("first"), opened)

        assertEquals(capacity, state.open("fourth"))
        assertEquals(clients.map { opened }, clients.map { state.status(LifecycleRequest(it)) })
        assertInstanceOf(LifecycleSubmission.Start::class.java, state.open("fourth"))
    }

    @Test
    fun `the result that was read last stays longest`() {
        var now = 0L
        val state = IdeLifecycleState(host, capacity = 2, nanoTime = { now++ })
        state.openAndRead("reads-again")
        state.openAndRead("reads-once")
        assertEquals(opened, state.status(LifecycleRequest("reads-again")))

        val _ = state.open("new")
        assertEquals(opened, state.status(LifecycleRequest("reads-again")))
        assertEquals(
            IdeLifecycleResult.Blocked(IdeLifecycleFailure.UNKNOWN_OPERATION),
            state.status(LifecycleRequest("reads-once")),
        )
    }

    private val capacity = LifecycleSubmission.Existing(IdeLifecycleResult.Blocked(IdeLifecycleFailure.CAPACITY))

    private fun IdeLifecycleState.pending(id: String) =
        IdeLifecycleResult.Pending(id, IdeLifecycleStage.OPENING, host.toString())

    private fun IdeLifecycleState.openAndRead(id: String) {
        assertInstanceOf(LifecycleSubmission.Start::class.java, open(id), id)
        complete(LifecycleRequest(id), opened)
        assertEquals(opened, status(LifecycleRequest(id)))
    }

    private fun IdeLifecycleState.open(id: String, root: String = "/workspace"): LifecycleSubmission =
        begin(
            IdeLifecycleCommand.Open(host = host.toString(), requestId = id, client = "client", root = root),
            LifecycleRequest(id),
            LifecycleClient("client"),
        )

    private companion object {
        const val MORE_THAN_KEPT = 1_000
        const val MINUTE_NANOS = 60_000_000_000L
        const val HOUR_NANOS = 60 * MINUTE_NANOS
    }
}
