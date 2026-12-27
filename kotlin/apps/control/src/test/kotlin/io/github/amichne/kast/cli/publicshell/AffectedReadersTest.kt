package io.github.amichne.kast.cli.publicshell

import io.github.amichne.kast.cli.rpc.AffectedReplyFixtures
import io.github.amichne.kast.cli.rpc.SitesReplyFixtures
import io.github.amichne.kast.kernel.Refinement
import io.github.amichne.kast.protocol.contract.SymbolKindDocument
import java.util.concurrent.CountDownLatch
import java.util.concurrent.CyclicBarrier
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicReference
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertInstanceOf
import org.junit.jupiter.api.Assertions.assertSame
import org.junit.jupiter.api.Assertions.assertThrows
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class AffectedReadersTest {
    @Test
    fun `reads overlap up to the Host capacity and answer in input order`() {
        // Each pair of reads meets here: a single reader would never pass, and the case would fail on its timeout.
        val pair = CyclicBarrier(2)
        val running = AtomicInteger()
        val highest = AtomicInteger()

        val answers =
            AffectedReaders.HOST_CAPACITY.each((1..6).toList()) { item ->
                highest.accumulateAndGet(running.incrementAndGet(), ::maxOf)
                pair.await(30, TimeUnit.SECONDS)
                running.decrementAndGet()
                item * 10
            }

        assertEquals(listOf(10, 20, 30, 40, 50, 60), answers)
        assertEquals(2, highest.get())
    }

    @Test
    fun `the first failure in input order is thrown as it is`() {
        val failure = IllegalStateException("read two")

        val thrown =
            assertThrows(IllegalStateException::class.java) {
                val _ = AffectedReaders.HOST_CAPACITY.each(listOf(1, 2, 3)) { if (it == 2) throw failure else it }
            }

        assertSame(failure, thrown)
    }

    @Test
    fun `an interrupted caller interrupts its reads and leaves only after they stop`() {
        val started = CountDownLatch(2)
        val stopped = AtomicInteger()
        val observed = AtomicReference<Pair<Throwable, Int>>()
        val caller = Thread {
            try {
                val _ =
                    AffectedReaders.HOST_CAPACITY.each(listOf(1, 2, 3)) {
                        started.countDown()
                        try {
                            CountDownLatch(1).await()
                        } finally {
                            stopped.incrementAndGet()
                        }
                    }
            } catch (cancelled: InterruptedException) {
                observed.set(cancelled to stopped.get())
            }
        }
        caller.start()
        assertTrue(started.await(30, TimeUnit.SECONDS))
        caller.interrupt()
        caller.join(30_000)

        assertInstanceOf(InterruptedException::class.java, observed.get().first)
        // The third read never starts.
        assertEquals(2, observed.get().second)
    }

    @Test
    fun `overlapping reads give the report that single reads give`() {
        val names = (1..5).map { "f$it" }
        val source = names.joinToString("") { "fun $it() = 2\n" }
        val file = "src/main/a.kt"
        val removed = names.joinToString("") { "-fun $it() = 1\n" }
        val added = names.joinToString("") { "+fun $it() = 2\n" }
        val diff = "diff --git a/$file b/$file\n--- a/$file\n+++ b/$file\n@@ -1,5 +1,5 @@\n$removed$added"
        val rows = names.mapIndexed { index, name ->
            val start = index * "fun f1() = 2\n".length
            AffectedReplyFixtures.declaration(
                "exact:v5:$name",
                SymbolKindDocument.FUNCTION,
                name,
                file,
                start,
                start + "fun f1() = 2".length,
            )
        }
        val replies =
            mapOf(
                listingAction(file) to AffectedReplyFixtures.listed(file, *rows.toTypedArray()),
                changedSetAction(names.map { "exact:v5:$it" }) to
                    AffectedReplyFixtures.changedSet(*rows.toTypedArray()),
            ) +
                names.associate { name ->
                    val request =
                        SitesRequest("exact:v5:$name", null, SitesCallableReferences.LISTED, SitesAccounting.OMITTED)
                    firstAction(request) to
                        SitesReplyFixtures.page(SitesReplyFixtures.reference("src/main/Use_$name.kt", 0))
                }
        val texts = mapOf(file to source) + names.associate { "src/main/Use_$it.kt" to "$it()\n" }
        fun report(readers: AffectedReaders): String {
            // An action with no reply fails the case: the map answers each read whatever order it comes in.
            val tool = SitesTool { action ->
                val reply = replies.getValue(action)
                SitesExchange(reply, preparePublicReply(reply))
            }
            val collected =
                AffectedCollector(git(diff), tool, files(texts), ScriptedDiagnostics(), readers)
                    .collect(AffectedRequest("main", null))
            return presentAffected(collected).also { assertInstanceOf(Refinement.Refined::class.java, collected) }.text
        }

        val single = report(AffectedReaders.ONE)

        assertTrue(names.all { "src/main/Use_$it.kt:1" in single })
        assertEquals(single, report(AffectedReaders.HOST_CAPACITY))
    }
}
