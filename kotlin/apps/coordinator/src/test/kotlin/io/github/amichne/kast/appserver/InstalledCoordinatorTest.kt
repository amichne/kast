package io.github.amichne.kast.appserver

import io.github.amichne.kast.kernel.Refinement
import io.ktor.client.HttpClient
import io.ktor.client.engine.cio.CIO
import io.ktor.client.plugins.websocket.WebSockets
import io.ktor.client.plugins.websocket.webSocket
import io.ktor.client.request.unixSocket
import io.ktor.client.request.url
import io.ktor.websocket.Frame
import io.ktor.websocket.readText
import io.ktor.websocket.send
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.attribute.PosixFilePermissions
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import kotlinx.serialization.json.*
import org.junit.jupiter.api.Assertions.*
import org.junit.jupiter.api.Test

class InstalledCoordinatorTest {
    @Test
    fun `management status reports no host attachment`() = withPayload { root, kast ->
        runBlocking {
            val activities = java.util.concurrent.CopyOnWriteArrayList<BrokerStartupActivity>()
            val options =
                (InstalledCoordinatorConfiguration.admit(
                        kast = kast,
                        user = root,
                        environment = mapOf("PATH" to "/usr/bin:/bin", "KAST_APP_SERVER_PUBLIC_ENDPOINT" to "private"),
                        activitySink =
                            BrokerStartupActivitySink {
                                activities += it
                                BrokerStartupActivityPublication.PUBLISHED
                            },
                    ) as Refinement.Refined)
                    .value
            val running =
                (InstalledCoordinator.start(options, unusedSemanticExecutor) as InstalledCoordinatorStart.Started)
                    .coordinator
            val client = HttpClient(CIO) { install(WebSockets) }
            try {
                withTimeout(5_000) {
                    client.webSocket({
                        url("ws://localhost${DaemonManagementProtocol.route}")
                        unixSocket(options.socket.path.toString())
                    }) {
                        send(
                            DaemonManagementProtocol.json.encodeToString(
                                DaemonManagementRequest.serializer(),
                                DaemonManagementRequest.Status(),
                            )
                        )
                        val reply =
                            DaemonManagementProtocol.json.decodeFromString<DaemonManagementResponse>(
                                (incoming.receive() as Frame.Text).readText()
                            )
                        assertTrue(reply is DaemonManagementResponse.Status, reply.toString())
                        assertEquals(
                            CoordinatorHostAttachment.UNOBSERVED,
                            (reply as DaemonManagementResponse.Status).coordinator.hostAttachment,
                        )
                    }
                }
                assertFalse(activities.any { it.stage == BrokerStartupStage.HOST_ADMISSION })
                assertFalse(Files.exists(root.resolve("state/run/u.sock")))
            } finally {
                client.close()
                running.close()
            }
        }
    }

    @Test
    fun `coordinator admission does not require a Codex executable`() = withPayload { root, kast ->
        assertTrue(
            InstalledCoordinatorConfiguration.admit(kast, root, mapOf("KAST_APP_SERVER_PUBLIC_ENDPOINT" to "private"))
                is Refinement.Refined,
            "workspace coordinator must admit an installed payload before any optional Codex host exists",
        )
        assertFalse(Files.exists(root.resolve(".codex")))
    }

    @Test
    fun `management refuses stale generation and stopped service before registry writes`() = withPayload { root, kast ->
        runBlocking {
            val options = privateOptions(kast, root)
            val running =
                (InstalledCoordinator.start(options, unusedSemanticExecutor) as InstalledCoordinatorStart.Started)
                    .coordinator
            val client = HttpClient(CIO) { install(WebSockets) }
            try {
                suspend fun exchange(request: DaemonManagementRequest): DaemonManagementResponse {
                    var result: DaemonManagementResponse? = null
                    withTimeout(5_000) {
                        client.webSocket({
                            url("ws://localhost${DaemonManagementProtocol.route}")
                            unixSocket(options.socket.path.toString())
                        }) {
                            send(
                                DaemonManagementProtocol.json.encodeToString(
                                    DaemonManagementRequest.serializer(),
                                    request,
                                )
                            )
                            result =
                                DaemonManagementProtocol.json.decodeFromString<DaemonManagementResponse>(
                                    (incoming.receive() as Frame.Text).readText()
                                )
                        }
                    }
                    return checkNotNull(result)
                }
                val observed =
                    (exchange(DaemonManagementRequest.Status()) as DaemonManagementResponse.Status).coordinator
                val target =
                    DaemonManagementTarget(
                        installationId = observed.installationId,
                        stateEpoch = observed.stateEpoch,
                        serviceGeneration = observed.serviceGeneration,
                        configurationIdentity = observed.configurationIdentity,
                    )
                val workspace = Files.createDirectory(root.resolve("workspace"))
                assertEquals(
                    DaemonManagementResponse.Rejected(
                        DaemonManagementRejection.Protocol(DaemonManagementFailure.IDENTITY_REJECTED)
                    ),
                    exchange(
                        DaemonManagementRequest.RegisterWorkspace(
                            target.copy(serviceGeneration = "stale"),
                            workspace.toString(),
                        )
                    ),
                )
                assertFalse(Files.exists(root.resolve("config/workspaces.json")))
                Files.writeString(options.serviceDirectory.resolve("stopped"), "")
                assertEquals(
                    DaemonManagementResponse.Rejected(
                        DaemonManagementRejection.Protocol(DaemonManagementFailure.LIFECYCLE_TRANSITION)
                    ),
                    exchange(DaemonManagementRequest.RegisterWorkspace(target, workspace.toString())),
                )
                assertEquals(
                    DaemonManagementResponse.Rejected(
                        DaemonManagementRejection.Protocol(DaemonManagementFailure.LIFECYCLE_TRANSITION)
                    ),
                    exchange(DaemonManagementRequest.Status()),
                )
                assertFalse(Files.exists(root.resolve("config/workspaces.json")))
            } finally {
                client.close()
                running.close()
            }
        }
    }

    private fun privateOptions(kast: Path, root: Path): InstalledCoordinatorOptions =
        (InstalledCoordinatorConfiguration.admit(kast, root, mapOf("KAST_APP_SERVER_PUBLIC_ENDPOINT" to "private"))
                as Refinement.Refined)
            .value

    private fun withPayload(test: (Path, Path) -> Unit) {
        val root = Files.createTempDirectory(Path.of("/tmp").toRealPath(), "kast-c-").toRealPath()
        try {
            for (directory in listOf("bin", "lib", "share")) Files.createDirectory(root.resolve(directory))
            val kast = Files.writeString(root.resolve("bin/kast"), "#!/bin/sh\nexit 0\n")
            Files.setPosixFilePermissions(kast, PosixFilePermissions.fromString("rwx------"))
            test(root, kast)
        } finally {
            Files.walk(root).use { paths -> paths.sorted(Comparator.reverseOrder()).forEach(Files::delete) }
        }
    }
}
