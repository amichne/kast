package io.github.amichne.kast.cli.direct

import io.github.amichne.kast.coordinator.DaemonOperationCall
import io.github.amichne.kast.coordinator.DaemonOperationClientRejection
import io.github.amichne.kast.coordinator.DaemonOperationFailure
import io.github.amichne.kast.coordinator.DaemonOperationResult
import io.github.amichne.kast.coordinator.query.PublicToolContract
import io.github.amichne.kast.coordinator.runtime.WorkspaceDemandCause
import io.github.amichne.kast.distribution.cli.WorkspaceQueryEnvironment
import io.github.amichne.kast.distribution.contract.ContainerFailure
import io.github.amichne.kast.distribution.contract.WorkspaceConfigurationConflict
import io.github.amichne.kast.distribution.contract.configuration.ConfigurationSource
import io.github.amichne.kast.distribution.managed.CanonicalRoot
import io.github.amichne.kast.kernel.Refinement
import io.github.amichne.kast.protocol.contract.IdeLifecycleFailure
import io.github.amichne.kast.protocol.registry.PublicToolIdentity
import io.github.amichne.kast.protocol.wire.presentation.CanonicalJsonDocument
import java.util.concurrent.CompletableFuture
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.ConcurrentLinkedQueue
import java.util.concurrent.Semaphore
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import org.junit.jupiter.api.Assertions.assertTrue

@Serializable private data class HostDocument(val host: String)

private val hostDocument = CanonicalJsonDocument.generated(HostDocument.serializer())

/** The scripted Host that answered [result]. */
internal fun host(result: DaemonOperationResult): String =
    Json.decodeFromString(HostDocument.serializer(), (result as DaemonOperationResult.Complete).document.value).host

internal val prepareRead = publicTool("runByName")
internal val retainedRead = publicTool("readRetained")

private fun publicTool(example: String): DaemonOperationCall {
    val arguments = PublicToolContract.examples(PublicToolIdentity.QUERY_SYMBOLS).examples.getValue(example).value
    val admitted = PublicToolContract.admit(PublicToolIdentity.QUERY_SYMBOLS, arguments)
    return DaemonOperationCall.PublicTool((admitted as Refinement.Refined).value)
}

internal fun unrecordedGradleHome(root: CanonicalRoot, requested: String) =
    DaemonOperationFailure.ManagedWorkspace(
        WorkspaceConfigurationConflict.GradleHome(
            "/recorded",
            requested,
            ConfigurationSource.PROCESS_ENVIRONMENT,
            "PROCESS_ENVIRONMENT",
            root.path.toString(),
        )
    )

private const val IDLE_SHUTDOWN = "KAST_HOST_IDLE_SHUTDOWN"

/** Scripted installed effects. Host labels are the workspace name and a global incarnation number. */
internal class ScriptedWorkspaces : ManagedWorkspaceAcquisition {
    val preparations = ConcurrentLinkedQueue<CanonicalRoot>()
    val reads = ConcurrentLinkedQueue<String>()
    /** The idle shutdown that each preparation would launch its Host with. */
    val launchedIdleShutdowns = ConcurrentLinkedQueue<String>()
    val leasedGradleHomes = ConcurrentLinkedQueue<Map<String, String>>()
    val closedHosts = ConcurrentLinkedQueue<String>()
    val reopened: MutableSet<String> = ConcurrentHashMap.newKeySet()
    val vanished: MutableSet<String> = ConcurrentHashMap.newKeySet()
    val openLeases = AtomicInteger()
    val interruptedPreparations = AtomicInteger()
    @Volatile var existingUnavailable = false
    /** Preparations that ask for one of these Gradle homes reject, as admission does for an unrecorded home. */
    val unrecordedGradleHomes: MutableSet<String> = ConcurrentHashMap.newKeySet()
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
        val gradleHome = environment.values["GRADLE_USER_HOME"].orEmpty()
        if (gradleHome in unrecordedGradleHomes)
            return@leased Refinement.Rejected(unrecordedGradleHome(root, gradleHome))
        launchedIdleShutdowns += environment.values[IDLE_SHUTDOWN].orEmpty()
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
        leasedGradleHomes += environment.values.filterKeys { it == "GRADLE_USER_HOME" }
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

    /** Production selects the identity from the two Host launch settings that reach the lease. */
    private fun identity(root: CanonicalRoot, environment: WorkspaceQueryEnvironment) =
        WorkspaceHostIdentity.of(
            root.path.resolve(".home"),
            environment.values.filterKeys { it == "KAST_HOST_MAX_HEAP_MIB" || it == IDLE_SHUTDOWN },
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
