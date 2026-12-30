package io.github.amichne.kast.coordinator.ide

import io.github.amichne.kast.distribution.managed.CanonicalRoot
import io.github.amichne.kast.distribution.managed.canonicalRootFixture
import io.github.amichne.kast.protocol.contract.HostedCompatibilityDocument
import io.github.amichne.kast.protocol.contract.IdeHostApplicationAdvertisement
import java.io.DataInputStream
import java.io.DataOutputStream
import java.net.StandardProtocolFamily
import java.net.UnixDomainSocketAddress
import java.nio.channels.Channels
import java.nio.channels.ServerSocketChannel
import java.nio.channels.SocketChannel
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.attribute.PosixFilePermissions
import java.security.MessageDigest
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.serializer
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNull

internal data class HostedSocketExchangeScript(
    val expected: List<String>,
    val describeMetadata: List<HostedCompatibilityDocument>,
    val omitEvidence: Boolean = false,
    val replaceSocketBeforeDescribeReply: Boolean = false,
)

/** Each exchange owns its temporary root, peer script and executor; no fixture state is shared across cases. */
internal class HostedSocketExchangeFixture {
    private val json = Json { encodeDefaults = true }

    fun exchange(
        expected: List<String>,
        metadata: HostedCompatibilityDocument,
        omitEvidence: Boolean = false,
        replaceSocketBeforeDescribeReply: Boolean = false,
        assert: (HostSocketClient, CanonicalRoot, ManagedDeploymentFixture) -> Unit,
    ) =
        exchange(
            script =
                HostedSocketExchangeScript(
                    expected = expected,
                    describeMetadata = expected.filter { it == "DESCRIBE" }.map { metadata },
                    omitEvidence = omitEvidence,
                    replaceSocketBeforeDescribeReply = replaceSocketBeforeDescribeReply,
                ),
            assert = assert,
        )

    fun exchange(
        script: HostedSocketExchangeScript,
        clientFactory: (ManagedDeploymentFixture) -> HostSocketClient = {
            HostSocketClient(it.home, it.configuration)
        },
        assert: (HostSocketClient, CanonicalRoot, ManagedDeploymentFixture) -> Unit,
    ) {
        val temporary = Files.createTempDirectory(Path.of("/tmp").toRealPath(), "khx-")
        val executor = Executors.newSingleThreadExecutor()
        val successors = ArrayList<ServerSocketChannel>()
        try {
            val deployment = ManagedDeploymentFixture(temporary)
            val home = deployment.home
            Files.writeString(home.resolve("settings.gradle.kts"), "")
            val root = canonicalRootFixture(home)
            val peer =
                peerFixture(
                    home = home,
                    application =
                        IdeHostApplicationAdvertisement(
                            deployment.identity("00000000-0000-0000-0000-000000000001"),
                            script.describeMetadata.first(),
                        ),
                    metadata = ArrayDeque(script.describeMetadata),
                    omitEvidence = script.omitEvidence,
                    replaceSocket = script.replaceSocketBeforeDescribeReply,
                    successors = successors,
                )
            ServerSocketChannel.open(StandardProtocolFamily.UNIX).use { server ->
                server.bind(UnixDomainSocketAddress.of(peer.socket))
                val worker =
                    executor.submit<List<String>> {
                        script.expected.map { operation ->
                            server.accept().use { channel -> peer.respond(channel, operation) }
                        }
                    }

                assert(clientFactory(deployment), root, deployment)
                assertEquals(script.expected, worker.get(5, TimeUnit.SECONDS))
                assertEquals(emptyList<HostedCompatibilityDocument>(), peer.metadata.toList())
                successors.forEach { assertNull(it.accept(), "unadmitted successor received a connection") }
            }
        } finally {
            executor.shutdownNow()
            successors.forEach { it.close() }
            cleanupHostedEndpointFixture(temporary.resolve("state/home"))
            Files.walk(temporary).use { paths -> paths.sorted(Comparator.reverseOrder()).forEach(Files::delete) }
        }
    }

    private fun peerFixture(
        home: Path,
        application: IdeHostApplicationAdvertisement,
        metadata: ArrayDeque<HostedCompatibilityDocument>,
        omitEvidence: Boolean,
        replaceSocket: Boolean,
        successors: MutableList<ServerSocketChannel>,
    ): PeerFixture {
        val digest =
            MessageDigest.getInstance("SHA-256").digest(home.toString().toByteArray()).take(16).joinToString("") {
                "%02x".format(java.util.Locale.ROOT, it)
            }
        val directory =
            Files.createDirectories(
                io.github.amichne.kast.distribution.contract.HostedEndpointPaths.family(
                        home,
                        io.github.amichne.kast.distribution.contract.HostedEndpointPaths.Family.SEMANTIC,
                    )
                    .resolve(digest)
            )
        Files.setPosixFilePermissions(directory, PosixFilePermissions.fromString("rwx------"))
        val socket = directory.resolve("host.sock")
        val descriptor = Descriptor(home.toString(), socket.toString(), application = application)
        Files.writeString(directory.resolve("endpoint.json"), json.encodeToString(serializer<Descriptor>(), descriptor))
        return PeerFixture(
            metadata = metadata,
            omitEvidence = omitEvidence,
            replaceSocket = replaceSocket,
            socket = socket,
            descriptor = descriptor,
            successors = successors,
        )
    }

    private inner class PeerFixture(
        val metadata: ArrayDeque<HostedCompatibilityDocument>,
        val omitEvidence: Boolean,
        val replaceSocket: Boolean,
        val socket: Path,
        val descriptor: Descriptor,
        val successors: MutableList<ServerSocketChannel>,
    ) {
        fun respond(channel: SocketChannel, operation: String): String {
            val input = DataInputStream(Channels.newInputStream(channel))
            val request = Json.parseToJsonElement(input.readNBytes(input.readInt()).decodeToString()).jsonObject
            val received = request.getValue("type").jsonPrimitive.content
            assertEquals(operation, received, "unexpected fixture request")
            val bytes = document(operation).toByteArray()
            if (replaceSocket) {
                Files.move(socket, socket.parent.resolve("retired.sock"))
                val successor = ServerSocketChannel.open(StandardProtocolFamily.UNIX)
                successors += successor
                successor.bind(UnixDomainSocketAddress.of(socket))
                successor.configureBlocking(false)
            }
            DataOutputStream(Channels.newOutputStream(channel)).apply {
                writeInt(bytes.size)
                write(bytes)
                flush()
            }
            return received
        }

        private fun document(operation: String): String {
            if (operation != "DESCRIBE") return json.encodeToString(serializer<Rejection>(), Rejection())
            val description = metadata.removeFirst()
            return if (omitEvidence) {
                json.encodeToString(
                    serializer<LegacyHost>(),
                    LegacyHost(descriptor.root, descriptor.host, descriptor.hostPid),
                )
            } else {
                json.encodeToString(
                    serializer<Host>(),
                    Host(
                        root = descriptor.root,
                        host = descriptor.host,
                        hostPid = descriptor.hostPid,
                        compatibility = description,
                    ),
                )
            }
        }
    }

    @Serializable
    data class Descriptor(
        val root: String,
        val socket: String,
        val type: String = "KAST_IDE_ENDPOINT",
        val protocol: Int = 3,
        val hostPid: Long = ProcessHandle.current().pid(),
        val host: String = "00000000-0000-0000-0000-000000000002",
        val querySchema: String = "kast.query.run.v11",
        val operations: List<String> = operations(),
        @kotlinx.serialization.EncodeDefault(kotlinx.serialization.EncodeDefault.Mode.NEVER)
        val application: IdeHostApplicationAdvertisement? = null,
    )

    @Serializable
    private data class Host(
        val root: String,
        val host: String,
        val hostPid: Long,
        val compatibility: HostedCompatibilityDocument,
        val type: String = "KAST_IDE_HOST",
        val protocol: Int = 3,
        val querySchema: String = "kast.query.run.v11",
        val indexAuthority: String = "existing_ide_kotlin_stub_index",
        val operations: List<String> = operations(),
    )

    @Serializable
    private data class Rejection(val type: String = "HOST_REJECTED", val failure: String = "INVALID_REQUEST")

    @Serializable
    private data class LegacyHost(
        val root: String,
        val host: String,
        val hostPid: Long,
        val type: String = "KAST_IDE_HOST",
        val protocol: Int = 3,
        val querySchema: String = "kast.query.run.v11",
        val indexAuthority: String = "existing_ide_kotlin_stub_index",
        val operations: List<String> = operations(),
    )

    companion object {
        private fun operations() =
            listOf(
                "DESCRIBE",
                "CLASS_LOOKUP",
                "DIRECT_SUPERTYPE",
                "QUERY_RUN",
                "SOURCE_READ",
                "DIAGNOSTIC_CHECK",
                "DECLARED_EFFECTS_CHECK",
                "CALL_REPLACEMENT_PLAN",
                "INSPECTION_RUN",
                "CHANGE_PLAN",
                "CHANGE_APPLY",
                "CHANGE_RECOVER",
                "CHANGE_RESTORE",
                "CHANGE_CLEANUP",
            )
    }
}
