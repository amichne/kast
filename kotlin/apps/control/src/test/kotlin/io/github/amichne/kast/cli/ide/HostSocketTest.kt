package io.github.amichne.kast.cli.ide

import io.github.amichne.kast.coordinator.ide.HostExchange
import io.github.amichne.kast.coordinator.ide.HostFailure
import io.github.amichne.kast.coordinator.ide.HostOperation
import io.github.amichne.kast.coordinator.ide.HostSocketClient
import io.github.amichne.kast.coordinator.ide.ManagedDeploymentFixture
import io.github.amichne.kast.coordinator.ide.cleanupHostedEndpointFixture
import io.github.amichne.kast.distribution.managed.canonicalRootFixture
import io.github.amichne.kast.kernel.Refinement
import io.github.amichne.kast.protocol.contract.DiagnosticCheckRequest
import io.github.amichne.kast.protocol.contract.IdeHostApplicationAdvertisement
import io.github.amichne.kast.protocol.contract.ProtocolCount
import io.github.amichne.kast.protocol.contract.ProtocolText
import io.github.amichne.kast.protocol.wire.presentation.OperationPreparation
import io.github.amichne.kast.protocol.wire.presentation.canonicalCliRequestPreparers
import java.net.StandardProtocolFamily
import java.net.UnixDomainSocketAddress
import java.nio.channels.Channels
import java.nio.channels.ServerSocketChannel
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.attribute.PosixFilePermissions
import java.security.MessageDigest
import java.util.UUID
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import kotlinx.serialization.json.*
import org.junit.jupiter.api.Assertions.*
import org.junit.jupiter.api.Tag
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.assertInstanceOf

@Tag("native")
class HostSocketTest {
    private val prepared =
        assertInstanceOf<OperationPreparation.Prepared>(
                canonicalCliRequestPreparers()
                    .diagnosticCheck
                    .prepare(
                        DiagnosticCheckRequest(
                            assertInstanceOf<Refinement.Refined<ProtocolText>>(ProtocolText.parse("src")).value,
                            assertInstanceOf<Refinement.Refined<ProtocolCount>>(ProtocolCount.parse(10)).value,
                        )
                    )
            )
            .request

    @Test
    fun `native framed client accepts the exact host and rejects oversized and invalid UTF8 responses`() {
        for (scenario in listOf("valid", "diagnostic", "oversized", "utf8", "truncated")) {
            val temporary = Files.createTempDirectory(Path.of("/tmp").toRealPath(), "kc-")
            val deployment = ManagedDeploymentFixture(temporary)
            val home = deployment.home
            val root = canonicalRootFixture(home)
            val digest =
                MessageDigest.getInstance("SHA-256").digest(home.toString().toByteArray()).take(16).joinToString("") {
                    "%02x".format(it)
                }
            val directory =
                io.github.amichne.kast.distribution.contract.HostedEndpointPaths.family(
                        home,
                        io.github.amichne.kast.distribution.contract.HostedEndpointPaths.Family.SEMANTIC,
                    )
                    .resolve(digest)
            Files.createDirectories(directory)
            Files.setPosixFilePermissions(directory, PosixFilePermissions.fromString("rwx------"))
            val socket = directory.resolve("host.sock")
            val host = UUID.fromString("00000000-0000-0000-0000-000000000001")
            val identity = deployment.identity(host.toString())
            Files.writeString(
                directory.resolve("endpoint.json"),
                HostedDescriptorFixture.endpoint(
                    home.toString(),
                    socket.toString(),
                    host,
                    application = IdeHostApplicationAdvertisement(identity, HostedDescriptorFixture.compatibility),
                ),
            )
            val executor = Executors.newSingleThreadExecutor()
            try {
                ServerSocketChannel.open(StandardProtocolFamily.UNIX).use { server ->
                    server.bind(UnixDomainSocketAddress.of(socket))
                    val response = HostedDescriptorFixture.status(home.toString(), host, identity.pid).toByteArray()
                    val task = executor.submit {
                        if (scenario == "diagnostic") {
                            server.accept().use { client ->
                                val input = java.io.DataInputStream(Channels.newInputStream(client))
                                val request =
                                    Json.parseToJsonElement(String(input.readNBytes(input.readInt()))).jsonObject
                                assertEquals("DESCRIBE", request["type"]?.jsonPrimitive?.content)
                                val output = java.io.DataOutputStream(Channels.newOutputStream(client))
                                output.writeInt(response.size)
                                output.write(response)
                                output.flush()
                            }
                        }
                        server.accept().use { client ->
                            val input = java.io.DataInputStream(Channels.newInputStream(client))
                            val request = Json.parseToJsonElement(String(input.readNBytes(input.readInt()))).jsonObject
                            if (scenario == "diagnostic") {
                                assertEquals(setOf("root", "type", "document"), request.keys)
                                assertEquals("DIAGNOSTIC_CHECK", request["type"]?.jsonPrimitive?.content)
                                assertEquals(prepared.document, request["document"]?.jsonPrimitive?.content)
                            } else assertEquals("DESCRIBE", request["type"]?.jsonPrimitive?.content)
                            val output = java.io.DataOutputStream(Channels.newOutputStream(client))
                            when (scenario) {
                                "valid" -> {
                                    output.writeInt(response.size)
                                    output.write(response)
                                }
                                "diagnostic" -> {
                                    val rejected = """{"type":"HOST_REJECTED","failure":"WRONG_ROOT"}""".toByteArray()
                                    output.writeInt(rejected.size)
                                    output.write(rejected)
                                }
                                "oversized" -> output.writeInt(65_537)
                                "utf8" -> {
                                    output.writeInt(2)
                                    output.write(byteArrayOf(0xC3.toByte(), 0x28))
                                }
                                "truncated" -> {
                                    output.writeInt(10)
                                    output.writeByte(0)
                                }
                            }
                            output.flush()
                        }
                    }
                    val operation =
                        if (scenario == "diagnostic")
                            assertInstanceOf<Refinement.Refined<HostOperation.Read>>(HostOperation.Read.admit(prepared))
                                .value
                        else HostOperation.Status
                    val answer = HostSocketClient(home, deployment.configuration).query(root, operation)
                    if (scenario == "valid") assertTrue(answer is HostExchange.Received, answer.toString())
                    else if (scenario == "diagnostic")
                        assertTrue(answer is HostExchange.HostRejected, answer.toString())
                    else assertEquals(HostExchange.Rejected(HostFailure.RESPONSE_REJECTED), answer)
                    task.get(3, TimeUnit.SECONDS)
                }
            } finally {
                executor.shutdownNow()
                cleanupHostedEndpointFixture(home)
                Files.walk(temporary).use { paths -> paths.sorted(Comparator.reverseOrder()).forEach(Files::delete) }
            }
        }
    }
}
