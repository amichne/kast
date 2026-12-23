package io.github.amichne.kast.cli.direct

import io.github.amichne.kast.coordinator.DaemonOperationCall
import io.github.amichne.kast.coordinator.DaemonOperationClientRejection
import io.github.amichne.kast.coordinator.DaemonOperationFailure
import io.github.amichne.kast.coordinator.DaemonOperationProtocolFailure
import io.github.amichne.kast.coordinator.DaemonOperationResult
import io.github.amichne.kast.coordinator.runtime.WorkspaceDemandCause
import io.github.amichne.kast.distribution.contract.HostSettingDifference
import io.github.amichne.kast.distribution.contract.HostSettingsComparison
import io.github.amichne.kast.distribution.contract.WorkspaceConfigurationConflict
import io.github.amichne.kast.distribution.managed.canonicalRootFixture
import io.github.amichne.kast.protocol.contract.IdeLifecycleFailure
import java.nio.file.Path
import java.util.concurrent.CompletableFuture
import java.util.concurrent.TimeUnit
import kotlin.time.Duration.Companion.seconds
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class ManagedCoordinatorOperationsTest {
    private val rootA = canonicalRootFixture(Path.of("/workspaces/a"))
    private val rootB = canonicalRootFixture(Path.of("/workspaces/b"))
    private val defaults = WorkspaceSettings.explicit(emptyMap())
    private val smallerHeap = WorkspaceSettings.explicit(mapOf(HEAP to "1024"))

    @Test
    fun `concurrent first requests for one workspace share one preparation and one Host`() = runBlocking {
        val workspaces = ScriptedWorkspaces().blockPreparation(rootA)
        ManagedCoordinatorOperations(SERVICE, workspaces).use { operations ->
            val requests = List(4) { async(Dispatchers.Default) { operations.execute(rootA, defaults, prepareRead) } }
            workspaces.awaitPreparationStart()
            workspaces.releasePreparation(rootA)

            assertEquals(List(4) { "a#1" }, requests.awaitAll().map(::host))
            assertEquals(listOf(rootA), workspaces.preparations.toList())
        }
    }

    @Test
    fun `a blocked preparation for one workspace does not delay another workspace`() = runBlocking {
        val workspaces = ScriptedWorkspaces().blockPreparation(rootA)
        ManagedCoordinatorOperations(SERVICE, workspaces).use { operations ->
            val first = async(Dispatchers.Default) { operations.execute(rootA, defaults, prepareRead) }
            workspaces.awaitPreparationStart()

            val other =
                try {
                    withTimeout(WAIT) { operations.execute(rootB, defaults, prepareRead) }
                } finally {
                    workspaces.releasePreparation(rootA)
                }

            assertEquals("b#1", host(other))
            assertEquals("a#2", host(first.await()))
        }
    }

    @Test
    fun `cancelling one waiter keeps the shared preparation for another waiter`() = runBlocking {
        val workspaces = ScriptedWorkspaces().blockPreparation(rootA)
        ManagedCoordinatorOperations(SERVICE, workspaces).use { operations ->
            val cancelled = async(Dispatchers.Default) { operations.execute(rootA, defaults, prepareRead) }
            workspaces.awaitPreparationStart()
            val remaining = async(Dispatchers.Default) { operations.execute(rootA, defaults, prepareRead) }
            cancelled.cancelAndJoin()
            workspaces.releasePreparation(rootA)

            assertEquals("a#1", host(withTimeout(WAIT) { remaining.await() }))
            assertEquals(listOf(rootA), workspaces.preparations.toList())
            assertEquals(0, workspaces.interruptedPreparations.get())
        }
    }

    @Test
    fun `a preparation whose only caller was cancelled keeps running and the next caller joins it`() = runBlocking {
        val workspaces = ScriptedWorkspaces().blockPreparation(rootA)
        ManagedCoordinatorOperations(SERVICE, workspaces).use { operations ->
            val cancelled = async(Dispatchers.Default) { operations.execute(rootA, defaults, prepareRead) }
            workspaces.awaitPreparationStart()
            withTimeout(WAIT) { cancelled.cancelAndJoin() }
            // The cancelled caller holds no lease. Only the lease of the preparation itself remains.
            assertEquals(1, workspaces.openLeases.get())
            assertEquals(WorkspacePhase.PREPARING, operations.phase(rootA))

            val next = async(Dispatchers.Default) { operations.execute(rootA, defaults, prepareRead) }
            workspaces.releasePreparation(rootA)
            assertEquals("a#1", host(withTimeout(WAIT) { next.await() }))
            assertEquals(listOf(rootA), workspaces.preparations.toList())
            assertEquals(0, workspaces.interruptedPreparations.get())
            assertEquals(0, workspaces.openLeases.get())
        }
    }

    @Test
    fun `closing the coordinator interrupts a preparation whose only caller was cancelled`() = runBlocking {
        val workspaces = ScriptedWorkspaces().blockPreparation(rootA)
        val operations = ManagedCoordinatorOperations(SERVICE, workspaces)
        val cancelled = async(Dispatchers.Default) { operations.execute(rootA, defaults, prepareRead) }
        workspaces.awaitPreparationStart()
        cancelled.cancelAndJoin()

        val closing = CompletableFuture.runAsync(operations::close)
        try {
            closing.get(WAIT.inWholeSeconds, TimeUnit.SECONDS)
        } finally {
            workspaces.releasePreparation(rootA)
            closing.get(WAIT.inWholeSeconds, TimeUnit.SECONDS)
        }

        assertEquals(1, workspaces.interruptedPreparations.get())
        assertEquals(null, operations.phase(rootA))
        assertEquals(lifecycleTransition, operations.execute(rootA, defaults, prepareRead))
        assertEquals(listOf(rootA), workspaces.preparations.toList())
    }

    @Test
    fun `explicit conflicting Host settings reject before a read and request-local settings reuse the Host`() =
        runBlocking {
            val workspaces = ScriptedWorkspaces()
            ManagedCoordinatorOperations(SERVICE, workspaces).use { operations ->
                assertEquals("a#1", host(operations.execute(rootA, defaults, prepareRead)))

                assertEquals(
                    hostConflict(HostSettingsComparison.PREPARED),
                    operations.execute(rootA, smallerHeap, prepareRead),
                )
                val debug = WorkspaceSettings.explicit(mapOf("KAST_DEBUG" to "1"))
                assertEquals("a#1", host(operations.execute(rootA, debug, prepareRead)))

                assertEquals(listOf(rootA), workspaces.preparations.toList())
                assertEquals(listOf("a#1", "a#1"), workspaces.reads.toList())
            }
        }

    @Test
    fun `existing authority rejects a conflicting explicit setting`() = runBlocking {
        val workspaces = ScriptedWorkspaces()
        ManagedCoordinatorOperations(SERVICE, workspaces).use { operations ->
            assertEquals("a#1", host(operations.execute(rootA, defaults, prepareRead)))
            assertEquals(
                hostConflict(HostSettingsComparison.PREPARED),
                operations.execute(rootA, smallerHeap, retainedRead),
            )
            assertEquals("existing", host(operations.execute(rootA, defaults, retainedRead)))
            assertEquals(listOf(rootA), workspaces.preparations.toList())
        }
    }

    @Test
    fun `a conflicting caller neither joins nor waits for another caller's preparation`() = runBlocking {
        val workspaces = ScriptedWorkspaces().blockPreparation(rootA)
        ManagedCoordinatorOperations(SERVICE, workspaces).use { operations ->
            val first = async(Dispatchers.Default) { operations.execute(rootA, defaults, prepareRead) }
            workspaces.awaitPreparationStart()

            assertEquals(
                hostConflict(HostSettingsComparison.PREPARING),
                withTimeout(WAIT) { operations.execute(rootA, smallerHeap, prepareRead) },
            )
            workspaces.releasePreparation(rootA)

            assertEquals("a#1", host(first.await()))
            assertEquals(listOf(rootA), workspaces.preparations.toList())
        }
    }

    @Test
    fun `draining one workspace settles its in-flight read and leaves another workspace operational`() = runBlocking {
        val workspaces = ScriptedWorkspaces()
        ManagedCoordinatorOperations(SERVICE, workspaces).use { operations ->
            assertEquals("a#1", host(operations.execute(rootA, defaults, prepareRead)))
            assertEquals("b#2", host(operations.execute(rootB, defaults, prepareRead)))
            workspaces.blockReads()
            val inFlight = async(Dispatchers.Default) { operations.execute(rootA, defaults, prepareRead) }
            workspaces.awaitReadStart()
            workspaces.allowReads("b#2")

            val drained = async(Dispatchers.Default) { operations.drain(rootA) }
            withTimeout(WAIT) {
                while (operations.phase(rootA) != WorkspacePhase.DRAINING) delay(POLL)
            }
            assertEquals(lifecycleTransition, operations.execute(rootA, defaults, prepareRead))
            assertEquals("b#2", host(withTimeout(WAIT) { operations.execute(rootB, defaults, prepareRead) }))
            assertEquals(emptyList<String>(), workspaces.closedHosts.toList())

            workspaces.releaseReads()
            assertEquals("a#1", host(inFlight.await()))
            assertEquals(WorkspaceDrain.DRAINED, withTimeout(WAIT) { drained.await() })
            assertEquals(listOf("a#1"), workspaces.closedHosts.toList())
            assertEquals(null, operations.phase(rootA))
            assertEquals(WorkspacePhase.READY, operations.phase(rootB))

            assertEquals("a#3", host(operations.execute(rootA, defaults, prepareRead)))
            assertEquals(WorkspaceDrain.NOT_REGISTERED, operations.drain(canonicalRootFixture(Path.of("/none"))))
        }
    }

    @Test
    fun `cancelling a caller during its read releases the request lease`() = runBlocking {
        val workspaces = ScriptedWorkspaces()
        ManagedCoordinatorOperations(SERVICE, workspaces).use { operations ->
            assertEquals("a#1", host(operations.execute(rootA, defaults, prepareRead)))
            workspaces.blockReads()
            val abandoned = async(Dispatchers.Default) { operations.execute(rootA, defaults, prepareRead) }
            workspaces.awaitReadStart()
            assertEquals(1, workspaces.openLeases.get())

            withTimeout(WAIT) { abandoned.cancelAndJoin() }
            assertEquals(0, workspaces.openLeases.get())
        }
    }

    @Test
    fun `two reads of one workspace run at the same time`() = runBlocking {
        val workspaces = ScriptedWorkspaces()
        ManagedCoordinatorOperations(SERVICE, workspaces).use { operations ->
            assertEquals("a#1", host(operations.execute(rootA, defaults, prepareRead)))
            workspaces.blockReads()
            val first = async(Dispatchers.Default) { operations.execute(rootA, defaults, prepareRead) }
            val second = async(Dispatchers.Default) { operations.execute(rootA, defaults, prepareRead) }
            workspaces.awaitReadStart()
            workspaces.awaitReadStart()
            assertEquals(2, workspaces.openLeases.get())

            workspaces.releaseReads()
            assertEquals(listOf("a#1", "a#1"), listOf(first.await(), second.await()).map(::host))
        }
    }

    @Test
    fun `idle Ready holds no lease while a read holds only its own request lease`() = runBlocking {
        val workspaces = ScriptedWorkspaces()
        ManagedCoordinatorOperations(SERVICE, workspaces).use { operations ->
            assertEquals("a#1", host(operations.execute(rootA, defaults, prepareRead)))
            assertEquals(0, workspaces.openLeases.get())
            assertEquals(WorkspacePhase.READY, operations.phase(rootA))

            workspaces.blockReads()
            val inFlight = async(Dispatchers.Default) { operations.execute(rootA, defaults, prepareRead) }
            workspaces.awaitReadStart()
            assertEquals(1, workspaces.openLeases.get())
            workspaces.releaseReads()
            inFlight.await()
            assertEquals(0, workspaces.openLeases.get())
        }
    }

    @Test
    fun `a vanished Host is replaced once with a fresh preparation and existing authority never prepares`() =
        runBlocking {
            val workspaces = ScriptedWorkspaces()
            ManagedCoordinatorOperations(SERVICE, workspaces).use { operations ->
                assertEquals("a#1", host(operations.execute(rootA, defaults, prepareRead)))
                workspaces.vanished += "a#1"

                assertEquals("a#2", host(operations.execute(rootA, defaults, prepareRead)))
                assertEquals(listOf(rootA, rootA), workspaces.preparations.toList())
                assertEquals(listOf("a#1"), workspaces.closedHosts.toList())

                workspaces.vanished += "a#2"
                workspaces.vanished += "a#3"
                assertEquals(hostUnavailable, operations.execute(rootA, defaults, prepareRead))
                assertEquals(listOf(rootA, rootA, rootA), workspaces.preparations.toList())

                workspaces.existingUnavailable = true
                assertEquals(hostUnavailable, operations.execute(rootB, defaults, retainedRead))
                assertEquals(listOf(rootA, rootA, rootA), workspaces.preparations.toList())
                assertEquals(0, workspaces.openLeases.get())
            }
        }

    @Test
    fun `a changed project target discards the binding without replaying the request`() = runBlocking {
        val workspaces = ScriptedWorkspaces()
        ManagedCoordinatorOperations(SERVICE, workspaces).use { operations ->
            assertEquals("a#1", host(operations.execute(rootA, defaults, prepareRead)))
            workspaces.reopened += "a#1"

            val mismatch =
                rejectedOperation(DaemonOperationFailure.Workspace("workspace", WorkspaceDemandCause.HostChanged))
            assertEquals(mismatch, operations.execute(rootA, defaults, prepareRead))
            assertEquals(listOf(rootA), workspaces.preparations.toList())
            assertEquals(listOf("a#1"), workspaces.closedHosts.toList())

            assertEquals("existing", host(operations.execute(rootA, defaults, retainedRead)))
            assertEquals(listOf(rootA), workspaces.preparations.toList())
            assertEquals("a#2", host(operations.execute(rootA, defaults, prepareRead)))
        }
    }

    @Test
    fun `workspace wait confirms a retained target and prepares again after a project-only change`() = runBlocking {
        val workspaces = ScriptedWorkspaces()
        ManagedCoordinatorOperations(SERVICE, workspaces).use { operations ->
            assertEquals("a#1", host(operations.execute(rootA, defaults, prepareRead)))
            val wait = DaemonOperationCall.PrepareWorkspace
            assertTrue(operations.execute(rootA, defaults, wait) is DaemonOperationResult.Complete)
            assertEquals(listOf(rootA), workspaces.preparations.toList())

            // The first Host remains alive, but its retained project target no longer exists.
            workspaces.reopened += "a#1"
            assertTrue(operations.execute(rootA, defaults, wait) is DaemonOperationResult.Complete)
            assertEquals(listOf(rootA, rootA), workspaces.preparations.toList())
            assertEquals(listOf("a#1"), workspaces.closedHosts.toList())
            assertEquals(listOf("a#1"), workspaces.reads.toList())
            assertEquals(0, workspaces.openLeases.get())
        }
    }

    @Test
    fun `workspace wait replaces a lost Host once and prepares at most once more for a stale replacement`() =
        runBlocking {
            val workspaces = ScriptedWorkspaces()
            ManagedCoordinatorOperations(SERVICE, workspaces).use { operations ->
                val wait = DaemonOperationCall.PrepareWorkspace
                assertTrue(operations.execute(rootA, defaults, wait) is DaemonOperationResult.Complete)
                workspaces.vanished += "a#1"
                assertTrue(operations.execute(rootA, defaults, wait) is DaemonOperationResult.Complete)
                assertEquals(listOf("a#1"), workspaces.closedHosts.toList())

                workspaces.reopened += "a#2"
                workspaces.reopened += "a#3"
                val mismatch =
                    rejectedOperation(DaemonOperationFailure.Workspace("workspace", WorkspaceDemandCause.HostChanged))
                assertEquals(mismatch, operations.execute(rootA, defaults, wait))
                assertEquals(List(3) { rootA }, workspaces.preparations.toList())
                assertEquals(listOf("a#1", "a#2", "a#3"), workspaces.closedHosts.toList())
                assertEquals(emptyList<String>(), workspaces.reads.toList())
                assertEquals(0, workspaces.openLeases.get())
            }
        }

    private fun hostConflict(stage: HostSettingsComparison) =
        rejectedOperation(
            DaemonOperationFailure.ManagedWorkspace(
                WorkspaceConfigurationConflict.HostSettings(
                    stage,
                    listOf(HEAP),
                    "/workspaces/a",
                    // The prepared Host inherited its heap; this caller named 1024 MiB.
                    listOf(HostSettingDifference(HEAP, prepared = null, requested = "1024")),
                )
            )
        )

    private val lifecycleTransition =
        DaemonOperationResult.Rejected(
            DaemonOperationClientRejection.Server(
                DaemonOperationFailure.Protocol(DaemonOperationProtocolFailure.LIFECYCLE_TRANSITION)
            )
        )

    private companion object {
        const val HEAP = "KAST_HOST_MAX_HEAP_MIB"
        val SERVICE = mapOf("PATH" to "/usr/bin:/bin")
        val WAIT = 10.seconds
        const val POLL = 5L

        val hostUnavailable =
            DaemonOperationResult.Rejected(
                DaemonOperationClientRejection.Server(
                    DaemonOperationFailure.Workspace(
                        "workspace",
                        WorkspaceDemandCause.Lifecycle(IdeLifecycleFailure.HOST_UNAVAILABLE),
                    )
                )
            )
    }
}
