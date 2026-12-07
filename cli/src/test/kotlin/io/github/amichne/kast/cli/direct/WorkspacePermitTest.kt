package io.github.amichne.kast.cli.direct

import kotlin.time.Duration.Companion.seconds
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.async
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import kotlinx.coroutines.yield
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test

class WorkspacePermitTest {
    private val permit = WorkspacePermit()
    private val order = mutableListOf<String>()

    @Test
    fun `an exclusive use waits for every running read`() = runBlocking {
        val readsHeld = List(2) { CompletableDeferred<Unit>() }
        val readsRelease = CompletableDeferred<Unit>()
        val reads =
            readsHeld.mapIndexed { index, held ->
                async {
                    permit.use(WorkspaceUse.READ) {
                        held.complete(Unit)
                        readsRelease.await()
                        order += "read$index"
                    }
                }
            }
        readsHeld.forEach { it.await() }
        val change = async { permit.use(WorkspaceUse.EXCLUSIVE) { order += "change" } }
        settle()
        assertEquals(emptyList<String>(), order)

        readsRelease.complete(Unit)
        withTimeout(WAIT) { (reads + change).forEach { it.await() } }
        assertEquals(listOf("read0", "read1", "change"), order)
    }

    @Test
    fun `a read that arrives after a waiting exclusive use runs after it`() = runBlocking {
        val readHeld = CompletableDeferred<Unit>()
        val readRelease = CompletableDeferred<Unit>()
        val running = async {
            permit.use(WorkspaceUse.READ) {
                readHeld.complete(Unit)
                readRelease.await()
                order += "running"
            }
        }
        readHeld.await()
        val change = async { permit.use(WorkspaceUse.EXCLUSIVE) { order += "change" } }
        settle()
        val later = async { permit.use(WorkspaceUse.READ) { order += "later" } }
        settle()
        assertEquals(emptyList<String>(), order)

        readRelease.complete(Unit)
        withTimeout(WAIT) { listOf(running, change, later).forEach { it.await() } }
        assertEquals(listOf("running", "change", "later"), order)
    }

    /** Lets every runnable coroutine on this single-threaded dispatcher reach its next suspension. */
    private suspend fun settle() = repeat(SETTLE_TURNS) { yield() }

    private companion object {
        val WAIT = 10.seconds
        const val SETTLE_TURNS = 64
    }
}
