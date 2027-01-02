package io.github.amichne.kast.coordinator

import io.github.amichne.kast.coordinator.runtime.UnixSocketPathOwnership
import io.github.amichne.kast.kernel.Refinement
import io.github.amichne.kast.platform.filesystem.UnixSocketOwnershipLeaseAcquisition
import java.net.StandardProtocolFamily
import java.net.UnixDomainSocketAddress
import java.nio.channels.ServerSocketChannel
import java.nio.file.Files
import java.nio.file.LinkOption.NOFOLLOW_LINKS
import java.nio.file.Path
import java.nio.file.StandardCopyOption
import java.nio.file.attribute.BasicFileAttributes
import java.nio.file.attribute.PosixFilePermissions
import java.security.MessageDigest
import java.util.HexFormat
import java.util.UUID
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.jupiter.api.Assertions.assertArrayEquals
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNotEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Assertions.fail
import org.junit.jupiter.api.Test

/** Startup admission of the installed semantic coordinator for independent concurrent clients. */
class InstalledSemanticStartupTest {
    @Test
    fun `a concurrent client joins the in-progress generation without a competing submission`() =
        withCoordinatorPayload { root, kast ->
            runBlocking {
                val readiness = InstalledSemanticCoordinator.readinessPath(root)
                val starting = CountDownLatch(1)
                val release = CountDownLatch(1)
                val sink = CoordinatorStartupActivitySink { activity ->
                    if (
                        activity == CoordinatorStartupActivity.Started(CoordinatorStartupStage.INSTALLATION_OWNERSHIP)
                    ) {
                        starting.countDown()
                        release.await(LATCH_SECONDS, TimeUnit.SECONDS)
                    }
                    CoordinatorStartupActivityPublication.PUBLISHED
                }
                val service =
                    async(Dispatchers.IO) {
                        InstalledCoordinator.start(options(root, kast, sink), semantic = unexpected)
                    }
                try {
                    assertTrue(starting.await(LATCH_SECONDS, TimeUnit.SECONDS))
                    val inProgress = readServiceState(readiness) as CoordinatorServiceStateDocument.Starting
                    assertRecordsCurrentStartupProcess(readiness)
                    val pauses = AtomicInteger()
                    val joined =
                        InstalledSemanticCoordinator.connect(
                            root,
                            readiness,
                            currentExecutable(),
                            submit = { fail("A client must not submit a competing service during startup") },
                            budgetMillis = TimeUnit.SECONDS.toMillis(LATCH_SECONDS),
                        ) {
                            pauses.incrementAndGet()
                            release.countDown()
                            delay(POLL_MILLIS)
                        }
                    val ready = readServiceState(readiness) as CoordinatorServiceStateDocument.Ready
                    assertEquals(inProgress.serviceInstanceId, (joined as Refinement.Refined).value.generation)
                    assertEquals(inProgress.serviceInstanceId, ready.serviceInstanceId)
                    assertEquals(ProcessHandle.current().pid(), joined.value.processId)
                    assertTrue(pauses.get() >= 1)
                } finally {
                    release.countDown()
                    (service.await() as? InstalledCoordinatorStart.Started)?.coordinator?.close()
                }
            }
        }

    @Test
    fun `an owned stale publication is retired under the start lock and replaced by a fresh generation`() =
        withCoordinatorPayload { root, kast ->
            runBlocking {
                val command = semanticLaunchFixture(root)
                val stale = writeReady(root, exitedPeer(command.executable))
                val submissions = AtomicInteger()
                var started: InstalledCoordinatorStart? = null
                val connected =
                    InstalledSemanticCoordinator.connect(
                        root,
                        command.readiness,
                        currentExecutable(),
                        submit = {
                            CoordinatorServiceStartLock.submitSemantic(command) {
                                submissions.incrementAndGet()
                                assertTrue(Files.notExists(command.readiness))
                                started = runBlocking {
                                    InstalledCoordinator.start(options(root, kast), semantic = unexpected)
                                }
                                Refinement.Refined(Unit)
                            }
                        },
                        budgetMillis = TimeUnit.SECONDS.toMillis(LATCH_SECONDS),
                    ) {
                        delay(POLL_MILLIS)
                    }
                try {
                    val generation = (connected as Refinement.Refined).value.generation
                    assertEquals(1, submissions.get())
                    assertNotEquals(stale.serviceInstanceId, generation)
                    assertEquals(
                        generation,
                        (readServiceState(command.readiness) as CoordinatorServiceStateDocument.Ready)
                            .serviceInstanceId,
                    )
                } finally {
                    (started as? InstalledCoordinatorStart.Started)?.coordinator?.close()
                }
            }
        }

    @Test
    fun `an installation shutdown fence rejects before stale retirement or submission`() =
        withFenceableCoordinatorPayload { root, _ ->
            runBlocking {
                val command = semanticLaunchFixture(root)
                val _ = writeReady(root, exitedPeer(command.executable))
                val retained = Files.readAllBytes(command.readiness)
                val _ = fenceInstallation(root)
                assertEquals(
                    Refinement.Rejected(SemanticCoordinatorStartupFailure.InstallationFenced),
                    connectWithoutSubmission(root, command),
                )
                assertEquals(
                    Refinement.Rejected(PersistentCoordinatorServiceFailure.DISABLED),
                    CoordinatorServiceStartLock.submitSemantic(command) {
                        fail("A fenced installation admitted a service")
                    },
                )
                assertArrayEquals(retained, Files.readAllBytes(command.readiness))
            }
        }

    @Test
    fun `a live foreign incarnation or foreign identity rejects without retirement or a competing service`() =
        withCoordinatorPayload { root, _ ->
            runBlocking {
                val command = semanticLaunchFixture(root)
                val current = ProcessHandle.current()
                val live =
                    SemanticCoordinatorPeer(
                        current.pid(),
                        current.info().startInstant().orElseThrow().toString(),
                        command.executable.toString(),
                        checkNotNull(CoordinatorExecutableRevision.capture(command.executable)),
                        "foreign",
                        "sha256:" + "1".repeat(64),
                    )
                for (document in listOf(live to identity(root), exitedPeer(command.executable) to FOREIGN_IDENTITY)) {
                    val _ = writeReady(root, document.first, document.second)
                    val retained = Files.readAllBytes(command.readiness)
                    assertEquals(
                        Refinement.Rejected(SemanticCoordinatorStartupFailure.OwnershipRejected),
                        connectWithoutSubmission(root, command),
                    )
                    assertEquals(
                        Refinement.Rejected(PersistentCoordinatorServiceFailure.READINESS_REJECTED),
                        CoordinatorServiceStartLock.submitSemantic(command) {
                            fail("Ambiguous ownership admitted a service")
                        },
                    )
                    assertArrayEquals(retained, Files.readAllBytes(command.readiness))
                    Files.delete(command.readiness)
                }
            }
        }

    @Test
    fun `a replaced in-progress generation rejects instead of joining its successor`() =
        withCoordinatorPayload { root, _ ->
            runBlocking {
                val command = semanticLaunchFixture(root)
                writeStarting(root, UUID.randomUUID())
                var replaced = false
                val outcome =
                    InstalledSemanticCoordinator.connect(
                        root,
                        command.readiness,
                        command.executable,
                        submit = { fail("A client must not submit while a generation is starting") },
                        budgetMillis = TimeUnit.SECONDS.toMillis(LATCH_SECONDS),
                    ) {
                        if (!replaced) {
                            replaced = true
                            replaceStarting(root, UUID.randomUUID())
                        }
                    }
                assertEquals(Refinement.Rejected(SemanticCoordinatorStartupFailure.GenerationReplaced), outcome)
            }
        }

    @Test
    fun `a live or legacy in-progress generation that never becomes ready exhausts the explicit startup budget`() =
        withCoordinatorPayload { root, _ ->
            runTest {
                val command = semanticLaunchFixture(root)
                // A record from before startup evidence, and one whose recorded startup process is still live.
                for (process in listOf(null, ServiceProcessIncarnation.capture(ProcessHandle.current()))) {
                    writeServiceState(command.readiness, starting(root, UUID.randomUUID(), process))
                    val retained = Files.readAllBytes(command.readiness)
                    val outcome =
                        InstalledSemanticCoordinator.connect(
                            root,
                            command.readiness,
                            command.executable,
                            submit = { fail("A client must not submit while a generation is starting") },
                            budgetMillis = POLL_MILLIS * 4,
                        ) {
                            delay(POLL_MILLIS)
                        }
                    assertEquals(Refinement.Rejected(SemanticCoordinatorStartupFailure.StartupTimedOut), outcome)
                    assertEquals(
                        Refinement.Refined(Unit),
                        CoordinatorServiceStartLock.submitSemantic(command) {
                            fail("A starting generation was replaced")
                        },
                    )
                    assertArrayEquals(retained, Files.readAllBytes(command.readiness))
                    Files.delete(command.readiness)
                }
            }
        }
}

/** A real Unix socket and a reaped peer in an isolated product layout. No publication is trusted on its own. */
class StaleCoordinatorSocketTest {
    @Test
    fun `matching inactive socket and exited peer retire together before submission`() =
        withCoordinatorPayload { root, _ ->
            val command = semanticLaunchFixture(root)
            val socket = bind(root).use { socketPath(root) }
            val _ = writeReady(root, exitedPeer(command.executable).copy(socketKey = key(socket)))
            var submissions = 0
            val result =
                CoordinatorServiceStartLock.submitSemantic(command) {
                    submissions++
                    assertTrue(Files.notExists(socket))
                    assertTrue(Files.notExists(command.readiness))
                    Refinement.Refined(Unit)
                }
            assertEquals(Refinement.Refined(Unit), result)
            assertEquals(1, submissions)
        }

    @Test
    fun `a socket retires after its disk got another device number`() = withCoordinatorPayload { root, _ ->
        val command = semanticLaunchFixture(root)
        val socket = bind(root).use { socketPath(root) }
        val inode = key(socket).substringAfter(",ino=")
        val _ = writeReady(root, exitedPeer(command.executable).copy(socketKey = "(dev=0,ino=$inode"))
        var submissions = 0
        val result =
            CoordinatorServiceStartLock.submitSemantic(command) {
                submissions++
                assertTrue(Files.notExists(socket))
                Refinement.Refined(Unit)
            }
        assertEquals(Refinement.Refined(Unit), result)
        assertEquals(1, submissions)
    }

    @Test
    fun `retirement consumes a crashed coordinator's publication and socket at either readiness path`() {
        for (legacy in listOf(false, true)) {
            withFenceableCoordinatorPayload { root, _ ->
                runBlocking {
                    val readiness =
                        if (legacy) InstalledSemanticCoordinator.legacyReadinessPath(root, root)
                        else InstalledSemanticCoordinator.readinessPath(root)
                    val command = semanticLaunchFixture(root, readiness)
                    Files.writeString(command.log, "coordinator log")
                    val socket = bind(root).use { socketPath(root) }
                    val _ =
                        writeReady(
                            root,
                            exitedPeer(command.executable).copy(socketKey = key(socket)),
                            readiness = readiness,
                        )
                    val _ = fenceInstallation(root)
                    assertEquals(SemanticCoordinatorRetirement.EXITED, retireFencedSemanticCoordinator(root, root))
                    assertTrue(Files.notExists(socket, NOFOLLOW_LINKS))
                    assertTrue(Files.notExists(readiness, NOFOLLOW_LINKS))
                }
            }
        }
    }

    @Test
    fun `replacement socket survives alongside the exited owner's publication`() = withCoordinatorPayload { root, _ ->
        val command = semanticLaunchFixture(root)
        val socket = bind(root).use { socketPath(root) }
        val _ = writeReady(root, exitedPeer(command.executable).copy(socketKey = key(socket)))
        // Keep the original inode allocated so a new socket cannot reuse its number.
        Files.move(socket, socket.resolveSibling("previous.sock"))
        bind(root).close()
        assertRetained(command, socket, PersistentCoordinatorServiceFailure.STALE_SOCKET_MISMATCH)
    }

    @Test
    fun `an active listener survives even when the stale publication names its exact inode`() =
        withCoordinatorPayload { root, _ ->
            val command = semanticLaunchFixture(root)
            bind(root).use {
                val socket = socketPath(root)
                val _ = writeReady(root, exitedPeer(command.executable).copy(socketKey = key(socket)))
                assertRetained(command, socket, PersistentCoordinatorServiceFailure.STALE_SOCKET_BUSY)
            }
        }

    @Test
    fun `an owner holding the lease excludes retirement even with a closed socket`() =
        withCoordinatorPayload { root, _ ->
            val command = semanticLaunchFixture(root)
            val socket = bind(root).use { socketPath(root) }
            val _ = writeReady(root, exitedPeer(command.executable).copy(socketKey = key(socket)))
            val acquired = UnixSocketPathOwnership.acquireLease(socket) as UnixSocketOwnershipLeaseAcquisition.Acquired
            acquired.lease.use {
                assertRetained(command, socket, PersistentCoordinatorServiceFailure.STALE_SOCKET_BUSY)
            }
        }

    @Test
    fun `a socket without a publication blocks startup and stays untouched`() = withCoordinatorPayload { root, _ ->
        val command = semanticLaunchFixture(root)
        val socket = bind(root).use { socketPath(root) }
        val before = key(socket)
        assertEquals(
            Refinement.Rejected(SemanticCoordinatorStartupFailure.SocketUnrecorded),
            runBlocking { connectWithoutSubmission(root, command) },
        )
        assertEquals(
            Refinement.Rejected(PersistentCoordinatorServiceFailure.SOCKET_UNRECORDED),
            CoordinatorServiceStartLock.submitSemantic(command) { fail("No socket owner was established") },
        )
        assertEquals(before, key(socket))
        assertTrue(Files.notExists(command.readiness))
    }

    private fun assertRetained(
        command: SemanticServiceLaunch,
        socket: Path,
        cause: PersistentCoordinatorServiceFailure,
    ) {
        val record = Files.readAllBytes(command.readiness)
        val before = key(socket)
        val result = runBlocking {
            InstalledSemanticCoordinator.connect(
                command.installation,
                command.readiness,
                command.executable,
                submit = { CoordinatorServiceStartLock.submitSemantic(command) { fail("Unexpected submission") } },
                budgetMillis = TimeUnit.SECONDS.toMillis(LATCH_SECONDS),
            ) {
                fail("Unexpected wait")
            }
        }
        assertEquals(Refinement.Rejected(SemanticCoordinatorStartupFailure.SubmissionRejected(cause)), result)
        assertArrayEquals(record, Files.readAllBytes(command.readiness))
        assertEquals(before, key(socket))
    }

    private fun socketPath(root: Path): Path = root.resolve("state/run/c.sock")

    private fun key(path: Path): String =
        checkNotNull(Files.readAttributes(path, BasicFileAttributes::class.java, NOFOLLOW_LINKS).fileKey()).toString()

    private fun bind(root: Path): ServerSocketChannel {
        val socket = socketPath(root)
        Files.createDirectories(socket.parent)
        Files.setPosixFilePermissions(socket.parent, PosixFilePermissions.fromString("rwx------"))
        val server = ServerSocketChannel.open(StandardProtocolFamily.UNIX)
        server.bind(UnixDomainSocketAddress.of(socket))
        Files.setPosixFilePermissions(socket, PosixFilePermissions.fromString("rw-------"))
        return server
    }
}

/** Recovery of an owned startup whose recorded process incarnation provably exited. */
class AbandonedSemanticStartupTest {
    @Test
    fun `an abandoned startup whose recorded process exited is retired and replaced by a fresh generation`() =
        withCoordinatorPayload { root, kast ->
            runBlocking {
                val command = semanticLaunchFixture(root)
                val current = ProcessHandle.current()
                // A reaped process, and a live process at the recorded pid whose start differs (a reused pid).
                val abandoned =
                    listOf(exitedProcess(), ServiceProcessIncarnation(current.pid(), "1970-01-01T00:00:00Z"))
                for (process in abandoned) {
                    val generation = UUID.randomUUID()
                    writeServiceState(command.readiness, starting(root, generation, process))
                    assertEquals(
                        Refinement.Rejected(WorkerControlFailure.RECOVERY_REQUIRED),
                        InstalledSemanticCoordinator.observe(root, command.readiness, command.executable),
                    )
                    val submissions = AtomicInteger()
                    var started: InstalledCoordinatorStart? = null
                    val connected =
                        InstalledSemanticCoordinator.connect(
                            root,
                            command.readiness,
                            currentExecutable(),
                            submit = {
                                CoordinatorServiceStartLock.submitSemantic(command) {
                                    submissions.incrementAndGet()
                                    assertTrue(Files.notExists(command.readiness))
                                    started = runBlocking {
                                        InstalledCoordinator.start(options(root, kast), semantic = unexpected)
                                    }
                                    Refinement.Refined(Unit)
                                }
                            },
                            budgetMillis = TimeUnit.SECONDS.toMillis(LATCH_SECONDS),
                        ) {
                            delay(POLL_MILLIS)
                        }
                    try {
                        val replacement = (connected as Refinement.Refined).value.generation
                        assertEquals(1, submissions.get())
                        assertNotEquals(generation.toString(), replacement)
                    } finally {
                        (started as? InstalledCoordinatorStart.Started)?.coordinator?.close()
                    }
                }
            }
        }

    @Test
    fun `an unproven startup incarnation rejects without retirement or a competing service`() =
        withFenceableCoordinatorPayload { root, _ ->
            runBlocking {
                val command = semanticLaunchFixture(root)
                // A non-positive pid, and a vanished pid whose recorded start is not an admitted instant.
                val unproven =
                    listOf(
                        ServiceProcessIncarnation(0, "1970-01-01T00:00:00Z"),
                        exitedProcess().copy(startedAt = "not-an-instant"),
                    )
                for (process in unproven) {
                    writeServiceState(command.readiness, starting(root, UUID.randomUUID(), process))
                    assertRejectedWithoutEffects(root, command)
                    Files.delete(command.readiness)
                }
            }
        }

    @Test
    fun `an exited startup never unlinks a foreign listener or FIFO at the unrecorded socket path`() =
        withFenceableCoordinatorPayload { root, _ ->
            runBlocking {
                val command = semanticLaunchFixture(root)
                val socket = Files.createDirectories(root.resolve("state/run")).resolve("c.sock")
                Files.setPosixFilePermissions(socket.parent, PosixFilePermissions.fromString("rwx------"))
                writeServiceState(command.readiness, starting(root, UUID.randomUUID(), exitedProcess()))
                ServerSocketChannel.open(StandardProtocolFamily.UNIX).use { listener ->
                    listener.bind(UnixDomainSocketAddress.of(socket))
                    assertRejectedWithoutEffects(root, command, socket)
                }
                Files.delete(socket)
                assertEquals(0, ProcessBuilder("/usr/bin/mkfifo", "-m", "600", socket.toString()).start().waitFor())
                assertRejectedWithoutEffects(root, command, socket)
            }
        }

    /** Ownership rejects at inspection, under the start lock, and in fenced retirement, leaving every file intact. */
    private suspend fun assertRejectedWithoutEffects(root: Path, command: SemanticServiceLaunch, socket: Path? = null) {
        val retained = Files.readAllBytes(command.readiness)
        val key = socket?.let { Files.readAttributes(it, BasicFileAttributes::class.java, NOFOLLOW_LINKS).fileKey() }
        assertEquals(
            Refinement.Rejected(SemanticCoordinatorStartupFailure.OwnershipRejected),
            connectWithoutSubmission(root, command),
        )
        assertEquals(
            Refinement.Rejected(PersistentCoordinatorServiceFailure.READINESS_REJECTED),
            CoordinatorServiceStartLock.submitSemantic(command) { fail("Ambiguous ownership admitted a service") },
        )
        val fence = fenceInstallation(root)
        assertEquals(SemanticCoordinatorRetirement.OWNERSHIP_UNPROVEN, retireFencedSemanticCoordinator(root, root))
        Files.delete(fence)
        assertArrayEquals(retained, Files.readAllBytes(command.readiness))
        if (socket != null)
            assertEquals(key, Files.readAttributes(socket, BasicFileAttributes::class.java, NOFOLLOW_LINKS).fileKey())
    }
}

private suspend fun connectWithoutSubmission(root: Path, command: SemanticServiceLaunch) =
    InstalledSemanticCoordinator.connect(
        root,
        command.readiness,
        command.executable,
        submit = { fail("Rejected ownership admitted a submission") },
        budgetMillis = TimeUnit.SECONDS.toMillis(LATCH_SECONDS),
    ) {
        fail("Rejected ownership must not wait")
    }

private fun exitedPeer(executable: Path): SemanticCoordinatorPeer {
    val process = exitedProcess()
    return SemanticCoordinatorPeer(
        process.pid,
        process.startedAt,
        executable.toString(),
        checkNotNull(CoordinatorExecutableRevision.capture(executable)),
        "stale",
        "sha256:" + "1".repeat(64),
    )
}

private fun writeReady(
    root: Path,
    peer: SemanticCoordinatorPeer,
    serviceIdentity: String = identity(root),
    readiness: Path = InstalledSemanticCoordinator.readinessPath(root),
): CoordinatorServiceStateDocument.Ready =
    CoordinatorServiceStateDocument.Ready(
            COORDINATOR_SERVICE_STATE_SCHEMA_VERSION,
            serviceIdentity,
            UUID.randomUUID().toString(),
            COORDINATOR_VERSION,
            peer,
        )
        .also { writeServiceState(readiness, it) }

private fun writeStarting(root: Path, generation: UUID) =
    writeServiceState(InstalledSemanticCoordinator.readinessPath(root), starting(root, generation))

private fun replaceStarting(root: Path, generation: UUID) {
    val readiness = InstalledSemanticCoordinator.readinessPath(root)
    val staging = readiness.resolveSibling(".replacement.partial")
    writeServiceState(staging, starting(root, generation))
    Files.move(staging, readiness, StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING)
}

private fun starting(root: Path, generation: UUID, process: ServiceProcessIncarnation? = null) =
    CoordinatorServiceStateDocument.Starting(
        COORDINATOR_SERVICE_STATE_SCHEMA_VERSION,
        identity(root),
        generation.toString(),
        COORDINATOR_VERSION,
        process,
    )

private fun options(
    root: Path,
    kast: Path,
    sink: CoordinatorStartupActivitySink = DisabledStartupActivity,
): InstalledCoordinatorOptions {
    val environment =
        mapOf(
            "BROKER_SERVICE_IDENTITY" to identity(root),
            "BROKER_READINESS_FILE" to InstalledSemanticCoordinator.readinessPath(root).toString(),
        )
    return (InstalledCoordinatorConfiguration.admit(kast, root, environment, sink) as Refinement.Refined).value
}

/** Derived independently from the launch contract: the SHA-256 of the canonical installation path. */
private fun identity(root: Path): String =
    "sha256:" + HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(root.toString().toByteArray()))

private fun currentExecutable(): Path = Path.of(ProcessHandle.current().info().command().orElseThrow()).toRealPath()

private val unexpected = CoordinatorOperationExecutor { _, _ -> error("Unexpected semantic request") }

/** Independent shape of the first publication: the writer's own pid and start instant. */
private fun assertRecordsCurrentStartupProcess(readiness: Path) {
    val recorded = Json.parseToJsonElement(Files.readString(readiness)).jsonObject.getValue("startupProcess")
    val current = ProcessHandle.current()
    assertEquals(
        mapOf("pid" to current.pid().toString(), "startedAt" to current.info().startInstant().orElseThrow().toString()),
        recorded.jsonObject.mapValues { it.value.jsonPrimitive.content },
    )
}

private const val LATCH_SECONDS = 30L
private const val POLL_MILLIS = 25L
private val FOREIGN_IDENTITY = "sha256:${"b".repeat(64)}"

/** A real process incarnation that has been reaped, so its recorded identity provably exited. */
internal fun exitedProcess(): ServiceProcessIncarnation {
    val process = ProcessBuilder("/bin/sleep", "30").start()
    val recorded = checkNotNull(ServiceProcessIncarnation.capture(process.toHandle()))
    process.destroyForcibly()
    process.waitFor()
    return recorded
}
