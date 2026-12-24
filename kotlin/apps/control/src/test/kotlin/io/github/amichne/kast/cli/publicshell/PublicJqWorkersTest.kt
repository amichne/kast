package io.github.amichne.kast.cli.publicshell

import io.github.amichne.kast.kernel.Refinement
import java.io.IOException
import java.nio.file.Path
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicInteger
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertThrows
import org.junit.jupiter.api.Test

/** Admission the pool applies before it starts or reuses a worker. */
class PublicJqWorkersTest {
    @Test
    fun `input limit and invalid text reject before any worker starts`() {
        val workers = PublicJqWorkers(start = { error("no worker may start") })
        for ((input, expected) in
            listOf("too large" to PublicJqFailure.BYTE_LIMIT, "\uD800" to PublicJqFailure.OUTPUT_INVALID)) {
            val result = workers.execute(request(input = input, bytes = "8")) as Refinement.Rejected
            assertEquals(expected, result.failure.failure, input)
        }
    }

    @Test
    fun `an already cancelled caller starts no worker`() {
        val workers = PublicJqWorkers(start = { error("no worker may start after cancellation") })
        Thread.currentThread().interrupt()
        try {
            assertThrows(InterruptedException::class.java) {
                val _ = workers.execute(request())
            }
        } finally {
            Thread.interrupted()
        }
    }

    @Test
    fun `a worker starts with no environment at the root and a launch failure stays private`() {
        val workers =
            PublicJqWorkers(
                start = { builder ->
                    assertEquals(emptyMap<String, String>(), builder.environment())
                    assertEquals(Path.of("/").toFile(), builder.directory())
                    assertEquals("--internal-entrypoint=jq", builder.command().last())
                    throw IOException("private launch failure")
                }
            )
        val missing = workers.execute(request()) as Refinement.Rejected
        assertEquals(PublicJqFailure.ENGINE_UNAVAILABLE, missing.failure.failure)
        assertFalse(missing.failure.prepared().text.contains("private launch failure"))
    }

    @Test
    fun `a request that only waited for a worker says so and starts none`() {
        val starting = CountDownLatch(1)
        val release = CountDownLatch(1)
        val starts = AtomicInteger()
        val workers =
            PublicJqWorkers(
                start = {
                    starts.incrementAndGet()
                    starting.countDown()
                    release.await()
                    throw IOException("the holder never gets a worker")
                },
                capacity = 1,
            )
        val holder = Executors.newSingleThreadExecutor()
        try {
            val held = holder.submit<Refinement<PublicJqCapture, PublicJqRejection>> { workers.execute(request()) }
            starting.await()
            val waited = workers.execute(request(timeout = "50")) as Refinement.Rejected
            assertEquals(PublicJqFailure.WORKER_WAIT_LIMIT, waited.failure.failure)
            assertEquals(PublicShellExit.ELAPSED, waited.failure.failure.exit)
            assertEquals(1, starts.get())
            release.countDown()
            assertEquals(PublicJqFailure.ENGINE_UNAVAILABLE, (held.get() as Refinement.Rejected).failure.failure)
        } finally {
            release.countDown()
            holder.shutdownNow()
        }
    }

    private fun request(
        input: String = "",
        bytes: String = "16777216",
        timeout: String = "5000",
    ): PublicJqProcessRequest {
        val command =
            (parsePublicCliArguments(
                    listOf(
                        "query",
                        "plan",
                        "--name",
                        "Order",
                        "--jq",
                        ".",
                        "--jq-max-bytes",
                        bytes,
                        "--jq-timeout-ms",
                        timeout,
                    )
                )
                    as Refinement.Refined)
                .value
        val options = (command.projection as PublicOutputProjection.Jq).options
        return PublicJqProcessRequest(PublicJqStage.FILTER, options.workerArgument, input, options.limits)
    }
}
