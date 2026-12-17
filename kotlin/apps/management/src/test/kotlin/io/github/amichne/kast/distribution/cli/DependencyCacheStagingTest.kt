package io.github.amichne.kast.distribution.cli

import io.github.amichne.kast.distribution.contract.configuration.WorkspaceDependencySharing
import io.github.amichne.kast.kernel.Refinement
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.attribute.PosixFilePermissions
import java.util.concurrent.CyclicBarrier
import java.util.concurrent.TimeUnit
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir

class DependencyCacheStagingTest {
    @Test
    fun `cache preparation overlaps profile staging and finishes before publication`() {
        val bothStarted = CyclicBarrier(2)
        var finished = false
        val result =
            stageWithDependencyCache(
                prepare = {
                    bothStarted.await(5, TimeUnit.SECONDS)
                    finished = true
                },
                stage = {
                    bothStarted.await(5, TimeUnit.SECONDS)
                    Refinement.Refined(Unit)
                },
            )
        assertEquals(Refinement.Refined(Unit), result)
        assertTrue(finished)
    }

    @Test
    fun `a cache lock failure cannot publish the staged profile or leave a staging directory`(
        @TempDir temporary: Path
    ) {
        val store =
            ContainerStore(
                temporary.toRealPath().resolve("store"),
                (ContainerPlatform.current() as Refinement.Refined).value,
            )
        val runtime = containerRuntimeFixture(store)
        val first =
            (store.admitCreation(
                    ContainerCommand.Create("first", null, null, false),
                    Files.createDirectory(temporary.resolve("first")),
                    WorkspaceDependencySharing.SHARED,
                ) as Refinement.Refined)
                .value
        Files.createDirectories(
            first.gradleHome.resolve("kast-dependency-snapshot.lock"),
            PosixFilePermissions.asFileAttribute(containerDirectoryMode),
        )
        val result = store.withStagedCreation<Unit>(first, runtime) { error("published after failure") }
        assertEquals(Refinement.Rejected(ContainerFailure.FILESYSTEM_UNAVAILABLE), result)
        Files.list(store.containers).use { assertEquals(0, it.count()) }
    }

    @Test
    fun `interrupted staging joins the cache worker and preserves cancellation`() {
        val started = CyclicBarrier(2)
        val release = java.util.concurrent.CountDownLatch(1)
        var finished = false
        try {
            val result =
                stageWithDependencyCache(
                    prepare = {
                        started.await(5, TimeUnit.SECONDS)
                        try {
                            release.await(5, TimeUnit.SECONDS)
                        } finally {
                            finished = true
                        }
                    },
                    stage = {
                        started.await(5, TimeUnit.SECONDS)
                        Thread.currentThread().interrupt()
                        Refinement.Refined(Unit)
                    },
                )
            assertTrue(Thread.interrupted())
            assertTrue(finished)
            assertEquals(Refinement.Rejected(ContainerFailure.CANCELLED_INTERRUPT), result)
        } finally {
            Thread.interrupted()
            release.countDown()
        }
    }
}
