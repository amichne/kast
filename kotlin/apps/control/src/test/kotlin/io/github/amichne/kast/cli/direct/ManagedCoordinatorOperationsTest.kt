package io.github.amichne.kast.cli.direct

import io.github.amichne.kast.appserver.DaemonOperationCall
import io.github.amichne.kast.appserver.DaemonOperationClientRejection
import io.github.amichne.kast.appserver.DaemonOperationFailure
import io.github.amichne.kast.appserver.DaemonOperationProtocolFailure
import io.github.amichne.kast.appserver.DaemonOperationResult
import io.github.amichne.kast.appserver.query.PublicToolContract
import io.github.amichne.kast.appserver.runtime.WorkspaceDemandCause
import io.github.amichne.kast.distribution.cli.WorkspaceQueryEnvironment
import io.github.amichne.kast.distribution.contract.ContainerFailure
import io.github.amichne.kast.distribution.contract.HostSettingDifference
import io.github.amichne.kast.distribution.contract.HostSettingsComparison
import io.github.amichne.kast.distribution.contract.WorkspaceConfigurationConflict
import io.github.amichne.kast.distribution.managed.CanonicalRoot
import io.github.amichne.kast.distribution.managed.canonicalRootFixture
import io.github.amichne.kast.kernel.Refinement
import io.github.amichne.kast.protocol.contract.IdeLifecycleFailure
import io.github.amichne.kast.protocol.registry.PublicToolIdentity
import io.github.amichne.kast.protocol.wire.presentation.CanonicalJsonDocument
import java.nio.file.Path
import java.util.concurrent.CompletableFuture
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.ConcurrentLinkedQueue
import java.util.concurrent.Semaphore
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import kotlin.time.Duration.Companion.seconds
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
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

    private fun host(result: DaemonOperationResult): String =
        Json.decodeFromString(HostDocument.serializer(), (result as DaemonOperationResult.Complete).document.value).host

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

        val prepareRead = publicTool("runByName")
        val retainedRead = publicTool("readRetained")

        fun publicTool(example: String): DaemonOperationCall {
            val arguments =
                PublicToolContract.examples(PublicToolIdentity.QUERY_SYMBOLS).examples.getValue(example).value
            val admitted = PublicToolContract.admit(PublicToolIdentity.QUERY_SYMBOLS, arguments)
            return DaemonOperationCall.PublicTool((admitted as Refinement.Refined).value)
        }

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

@Serializable private data class HostDocument(val host: String)

private val hostDocument = CanonicalJsonDocument.generated(HostDocument.serializer())

/** Scripted installed effects. Host labels are the workspace name and a global incarnation number. */
private class ScriptedWorkspaces : ManagedWorkspaceAcquisition {
    val preparations = ConcurrentLinkedQueue<CanonicalRoot>()
    val reads = ConcurrentLinkedQueue<String>()
    val closedHosts = ConcurrentLinkedQueue<String>()
    val reopened: MutableSet<String> = ConcurrentHashMap.newKeySet()
    val vanished: MutableSet<String> = ConcurrentHashMap.newKeySet()
    val openLeases = AtomicInteger()
    val interruptedPreparations = AtomicInteger()
    @Volatile var existingUnavailable = false
    private val incarnations = AtomicInteger()
    private val preparationGates = ConcurrentHashMap<CanonicalRoot, CompletableFuture<Unit>>()
    private val preparationStarts = Semaphore(0)
    private val readStarts = Semaphore(0)
    @Volatile private var readGate: CompletableFuture<Unit> = CompletableFuture.completedFuture(Unit)
    private val unblockedHosts: MutableSet<String> = ConcurrentHashMap.newKeySet()

    fun blockPreparation(root: CanonicalRoot) = apply { preparationGates[root] = CompletableFuture() }

    fun releasePreparation(root: CanonicalRoot) {
        preparationGates.getValue(root).complete(Unit)
    }

    fun awaitPreparationStart() = assertTrue(preparationStarts.tryAcquire(10, TimeUnit.SECONDS))

    fun blockReads() {
        readGate = CompletableFuture()
    }

    fun allowReads(host: String) {
        unblockedHosts += host
    }

    fun releaseReads() {
        readGate.complete(Unit)
    }

    fun awaitReadStart() = assertTrue(readStarts.tryAcquire(10, TimeUnit.SECONDS))

    override fun prepare(
        root: CanonicalRoot,
        environment: WorkspaceQueryEnvironment,
    ): Refinement<PreparedWorkspaceBinding, DaemonOperationFailure> = leased {
        preparations += root
        preparationStarts.release()
        try {
            preparationGates[root]?.get(20, TimeUnit.SECONDS)
        } catch (_: InterruptedException) {
            interruptedPreparations.incrementAndGet()
            return@leased Refinement.Rejected(
                DaemonOperationFailure.ManagedWorkspace(ContainerFailure.CANCELLED_INTERRUPT)
            )
        }
        val host = "${root.path.fileName}#${incarnations.incrementAndGet()}"
        Refinement.Refined(
            PreparedWorkspaceBinding(identity(root, environment), { _, _ -> read(host) }, { readiness(host) }) {
                closedHosts += host
            }
        )
    }

    override fun <T> withRequestLease(
        root: CanonicalRoot,
        environment: WorkspaceQueryEnvironment,
        expected: WorkspaceHostIdentity,
        action: () -> T,
    ): Refinement<T, DaemonOperationFailure> = leased {
        identity(root, environment).conflictWith(root, expected)?.let {
            return@leased Refinement.Rejected(it)
        }
        Refinement.Refined(action())
    }

    override fun existing(
        root: CanonicalRoot,
        environment: WorkspaceQueryEnvironment,
        operation: DaemonOperationCall,
        expected: WorkspaceHostIdentity?,
    ): DaemonOperationResult = leased {
        if (expected != null)
            identity(root, environment).conflictWith(root, expected)?.let {
                return@leased rejectedOperation(it)
            }
        if (existingUnavailable)
            DaemonOperationResult.Rejected(
                DaemonOperationClientRejection.Server(
                    DaemonOperationFailure.Workspace(
                        "workspace",
                        WorkspaceDemandCause.Lifecycle(IdeLifecycleFailure.HOST_UNAVAILABLE),
                    )
                )
            )
        else DaemonOperationResult.Complete(hostDocument.create(HostDocument("existing")))
    }

    /** The scripted exact-target inspection: a reopened project or a vanished Host no longer serves [host]. */
    private fun readiness(host: String): Refinement<Unit, DaemonOperationFailure> =
        when (host) {
            in reopened ->
                Refinement.Rejected(DaemonOperationFailure.Workspace("workspace", WorkspaceDemandCause.HostChanged))
            in vanished ->
                Refinement.Rejected(
                    DaemonOperationFailure.Workspace(
                        "workspace",
                        WorkspaceDemandCause.Lifecycle(IdeLifecycleFailure.HOST_UNAVAILABLE),
                    )
                )
            else -> Refinement.Refined(Unit)
        }

    private fun read(host: String): DaemonOperationResult {
        when (val current = readiness(host)) {
            is Refinement.Rejected -> return rejectedOperation(current.failure)
            is Refinement.Refined -> Unit
        }
        val blocked = readGate
        if (host !in unblockedHosts && !blocked.isDone) {
            readStarts.release()
            blocked.get(20, TimeUnit.SECONDS)
        }
        reads += host
        return DaemonOperationResult.Complete(hostDocument.create(HostDocument(host)))
    }

    /** The fake Host identity is derived only from the explicit heap setting that reaches the lease. */
    private fun identity(root: CanonicalRoot, environment: WorkspaceQueryEnvironment) =
        WorkspaceHostIdentity(
            root.path.resolve(".home"),
            environment.values.filterKeys { it == "KAST_HOST_MAX_HEAP_MIB" },
        )

    private inline fun <T> leased(action: () -> T): T {
        openLeases.incrementAndGet()
        try {
            return action()
        } finally {
            openLeases.decrementAndGet()
        }
    }
}
