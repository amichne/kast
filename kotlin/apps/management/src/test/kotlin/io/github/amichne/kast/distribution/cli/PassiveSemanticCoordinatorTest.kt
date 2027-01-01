package io.github.amichne.kast.distribution.cli

import io.github.amichne.kast.distribution.contract.CoordinatorHostProfile
import io.github.amichne.kast.distribution.contract.InstallationLayout
import java.net.StandardProtocolFamily
import java.net.UnixDomainSocketAddress
import java.nio.channels.ServerSocketChannel
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.attribute.BasicFileAttributes
import java.nio.file.attribute.PosixFilePermissions
import java.time.Duration
import java.time.Instant
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTimeout
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test

/** The semantic coordinator publishes a readiness record and a private socket; passive status reads nothing else. */
class PassiveSemanticCoordinatorTest {
    // A short root keeps the private socket beneath the platform's socket path limit.
    private val installation = Files.createTempDirectory(Path.of("/tmp").toRealPath(), "kc-")
    private val state = InstallationLayout.of(installation).state
    private val started = ProcessHandle.current().info().startInstant().orElseThrow()

    @BeforeEach
    fun installed() {
        val manifest = SemanticFixtureManifest(3, installation.toString())
        Files.writeString(installation.resolve("installation.json"), Json.encodeToString(manifest))
    }

    @AfterEach
    fun removed() {
        assertTrue(installation.toFile().deleteRecursively())
    }

    @Test
    fun `running coordinator reports the version its own status exchange returned`() {
        publish(ready(started))
        val requests = mutableListOf<Path>()
        val observed = observeRuntime(installation) { socket, _ -> reply().also { requests.add(socket) } }
        assertEquals(listOf(state.run.coordinatorSocket), requests)
        assertEquals(Observation.verified("0.0.4808"), observed.loadedVersion)
        // The exchange counts Codex sessions and Codex-prepared workspaces, so it cannot list semantic workspaces.
        assertEquals("NOT_OBSERVED_BY_COORDINATOR", observed.activeWorkspaces.reason)
        assertEquals("NOT_OBSERVED_BY_COORDINATOR", observed.liveConnections.reason)
    }

    @Test
    fun `running coordinator is observed beside an earlier coordinator epoch`() {
        Files.createDirectories(state.directory)
        Files.writeString(state.directory.resolve("epoch.json"), "left by an earlier coordinator")
        publish(ready(started))
        assertEquals(Observation.verified("0.0.4808"), observeRuntime(installation) { _, _ -> reply() }.loadedVersion)
    }

    @Test
    fun `readiness that an earlier release keyed by its Codex home does not stand in for this coordinator`() {
        publish(ready(started), state.legacyReadiness(CoordinatorHostProfile.of(CODEX_HOME)))
        assertEquals(RuntimeObservationFailure.COORDINATOR_NOT_RUNNING, failureWithoutExchange())
    }

    @Test
    fun `an earlier coordinator epoch without a readiness record means the coordinator is not running`() {
        Files.createDirectories(state.directory)
        Files.writeString(state.directory.resolve("epoch.json"), "left by an earlier coordinator")
        assertEquals(RuntimeObservationFailure.COORDINATOR_NOT_RUNNING, failureWithoutExchange())
    }

    @Test
    fun `missing installation manifest is reported without contacting the socket`() {
        Files.delete(installation.resolve("installation.json"))
        assertEquals(RuntimeObservationFailure.MANIFEST_UNAVAILABLE, failureWithoutExchange())
    }

    @Test
    fun `no readiness record and no socket means the coordinator is not running`() {
        assertEquals(RuntimeObservationFailure.COORDINATOR_NOT_RUNNING, failureWithoutExchange())
    }

    @Test
    fun `an exited coordinator with a matching socket still needs a lease and listener check`() {
        withListener {
            val key = Files.readAttributes(state.run.coordinatorSocket, BasicFileAttributes::class.java).fileKey()
            publish(ready(started.minusSeconds(1), key.toString()))
            assertEquals(RuntimeObservationFailure.COORDINATOR_SOCKET_REMAINS, failureWithoutExchange())
            assertTrue(Files.notExists(state.run.directory.resolve("c.sock.lock")))
        }
    }

    @Test
    fun `a different socket blocks startup after the recorded peer exited`() {
        publish(ready(started.minusSeconds(1), "previous"))
        withListener {
            assertEquals(RuntimeObservationFailure.COORDINATOR_SOCKET_MISMATCH, failureWithoutExchange())
            assertTrue(Files.exists(state.run.coordinatorSocket))
            assertTrue(Files.notExists(state.run.directory.resolve("c.sock.lock")))
        }
    }

    @Test
    fun `an unverifiable socket cannot be mistaken for a stopped service`() {
        publish(ready(started.minusSeconds(1), "previous"))
        Files.createDirectories(state.run.directory)
        Files.writeString(state.run.coordinatorSocket, "unrelated")
        assertEquals(RuntimeObservationFailure.COORDINATOR_SOCKET_UNVERIFIED, failureWithoutExchange())
        assertEquals("unrelated", Files.readString(state.run.coordinatorSocket))
    }

    @Test
    fun `socket without a readiness record proves neither state`() {
        withListener { assertEquals(RuntimeObservationFailure.COORDINATOR_SOCKET_UNRECORDED, failureWithoutExchange()) }
    }

    @Test
    fun `starting record follows the process that wrote it`() {
        publish(starting(started))
        assertEquals(RuntimeObservationFailure.COORDINATOR_STARTING, failureWithoutExchange())
        publish(starting(started.minusSeconds(1)))
        assertEquals(RuntimeObservationFailure.COORDINATOR_NOT_RUNNING, failureWithoutExchange())
    }

    @Test
    fun `failed startup stays distinct from a coordinator that was never started`() {
        publish(SemanticFixtureReadiness("rejected", failure = "SERVER_REJECTED"))
        assertEquals(RuntimeObservationFailure.COORDINATOR_STARTUP_REJECTED, failureWithoutExchange())
    }

    @Test
    fun `malformed reply and foreign identity never report a version`() {
        publish(ready(started))
        assertEquals(RuntimeObservationFailure.RESPONSE_REJECTED, failure { "not a status document" })
        assertEquals(RuntimeObservationFailure.IDENTITY_MISMATCH, failure { reply(installationId = digest('c')) })
        assertEquals(RuntimeObservationFailure.IDENTITY_MISMATCH, failure { reply(generation = OTHER_GENERATION) })
    }

    @Test
    fun `damaged readiness record is rejected`() {
        publish(ready(started))
        Files.writeString(readiness(), "damaged")
        assertEquals(RuntimeObservationFailure.READINESS_REJECTED, failureWithoutExchange())
    }

    @Test
    fun `live process that never answers is bounded and not reported as stopped`() {
        publish(ready(started))
        withListener {
            assertTimeout(Duration.ofSeconds(10)) {
                assertNull(boundedExchange(state.run.coordinatorSocket, runtimeStatusRequestDocument()))
            }
        }
        assertEquals(RuntimeObservationFailure.EXCHANGE_UNAVAILABLE, failure { null })
    }

    @Test
    fun `record of another service is rejected`() {
        publish(SemanticFixtureReadiness("ready", serviceIdentity = digest('d')))
        assertEquals(RuntimeObservationFailure.READINESS_REJECTED, failureWithoutExchange())
    }

    private fun failure(exchange: () -> String?): RuntimeObservationFailure =
        (observeRuntime(installation) { _, _ -> exchange() } as PassiveRuntimeObservation.Rejected).failure

    private fun failureWithoutExchange(): RuntimeObservationFailure = failure { error("Unexpected exchange") }

    private fun readiness(): Path = state.coordinatorReadiness

    private fun publish(record: SemanticFixtureReadiness, path: Path = readiness()) {
        Files.createDirectories(path.parent)
        val owned = record.copy(serviceIdentity = record.serviceIdentity ?: "sha256:${sha256Text("$installation")}")
        Files.writeString(path, Json { explicitNulls = false }.encodeToString(owned))
    }

    private fun ready(startedAt: Instant, socketKey: String? = null) =
        SemanticFixtureReadiness(
            "ready",
            semanticPeer = SemanticFixturePeer(ProcessHandle.current().pid(), "$startedAt", INSTALLATION_ID, socketKey),
        )

    private fun starting(startedAt: Instant) =
        SemanticFixtureReadiness(
            "starting",
            startupProcess = SemanticFixtureProcess(ProcessHandle.current().pid(), "$startedAt"),
        )

    /** Listens on the private socket and never answers. */
    private fun withListener(action: () -> Unit) {
        Files.createDirectories(state.run.directory)
        ServerSocketChannel.open(StandardProtocolFamily.UNIX).use {
            Files.setPosixFilePermissions(state.run.directory, PosixFilePermissions.fromString("rwx------"))
            it.bind(UnixDomainSocketAddress.of(state.run.coordinatorSocket))
            Files.setPosixFilePermissions(state.run.coordinatorSocket, PosixFilePermissions.fromString("rw-------"))
            action()
        }
    }

    private fun reply(installationId: String = INSTALLATION_ID, generation: String = GENERATION): String =
        Json.encodeToString(
            SemanticFixtureStatus(
                "status",
                SemanticFixtureCoordinator(installationId, generation, generation, "configuration"),
                SemanticFixtureProjection("0.0.4808", emptyList(), null, emptyList()),
            )
        )
}

private const val CODEX_HOME = "/fixture/codex"
private const val GENERATION = "9a3f2a15-b973-4dd2-80ba-cc89bb6f07d9"
private const val OTHER_GENERATION = "12345678-1234-1234-1234-123456789abc"
private val INSTALLATION_ID = digest('a')

private fun digest(character: Char): String = "sha256:" + character.toString().repeat(64)

@Serializable private data class SemanticFixtureManifest(val schemaVersion: Int, val installationRoot: String)

@Serializable
private data class SemanticFixtureReadiness(
    val state: String,
    val serviceIdentity: String? = null,
    val semanticPeer: SemanticFixturePeer? = null,
    val startupProcess: SemanticFixtureProcess? = null,
    val failure: String? = null,
    @kotlinx.serialization.Required val schemaVersion: Int = 3,
    @kotlinx.serialization.Required val serviceInstanceId: String = GENERATION,
    @kotlinx.serialization.Required val brokerVersion: String = "0.7.0",
)

@Serializable
private data class SemanticFixturePeer(
    val pid: Long,
    val startedAt: String,
    val installationId: String,
    val socketKey: String?,
)

@Serializable private data class SemanticFixtureProcess(val pid: Long, val startedAt: String)

@Serializable
private data class SemanticFixtureCoordinator(
    val installationId: String,
    val stateEpoch: String,
    val serviceGeneration: String,
    val configurationIdentity: String,
)

@Serializable
private data class SemanticFixtureProjection(
    val loadedVersion: String?,
    val activeWorkspaces: List<String>,
    val liveConnections: Int?,
    val hostedServices: List<String>,
)

@Serializable
private data class SemanticFixtureStatus(
    val type: String,
    val coordinator: SemanticFixtureCoordinator,
    val projection: SemanticFixtureProjection,
)
