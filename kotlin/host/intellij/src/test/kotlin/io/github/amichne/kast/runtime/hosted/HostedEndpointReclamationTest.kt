package io.github.amichne.kast.runtime.hosted

import io.github.amichne.kast.kernel.Refinement
import io.github.amichne.kast.workspace.contract.CanonicalWorkspaceRoot
import io.github.amichne.kast.workspace.contract.IdeReadHostLifetime
import java.net.StandardProtocolFamily
import java.net.UnixDomainSocketAddress
import java.nio.channels.ServerSocketChannel
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.attribute.FileTime
import java.nio.file.attribute.PosixFilePermissions
import java.util.UUID
import kotlinx.serialization.json.Json
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.condition.EnabledOnOs
import org.junit.jupiter.api.condition.OS

class HostedEndpointReclamationTest {
    @Test
    fun `long private homes do not consume the Unix socket path budget`() {
        val home = Path.of("/Users/" + "workspace".repeat(40) + "/state/home")
        val root = CanonicalWorkspaceRoot.fromCanonicalPath(Path.of("/workspace")) as Refinement.Refined
        val directory = OwnedHostedEndpoint.directory(home, root.value)
        assertTrue(directory.resolve("host.sock").toString().toByteArray().size <= 100)
        assertTrue(directory.startsWith(Path.of("/tmp").toRealPath()))
    }

    @Test
    @EnabledOnOs(OS.LINUX)
    fun `unreaped zombie endpoint is reclaimed without signalling its parent`() = fixture { directory, root, host ->
        val parent =
            ProcessBuilder(
                    "python3",
                    "-c",
                    "import os,sys; pid=os.fork(); " +
                        "os._exit(0) if pid == 0 else None; " +
                        "os.waitid(os.P_PID,pid,os.WEXITED|os.WNOWAIT); " +
                        "print(pid,flush=True); sys.stdin.readline(); os.waitpid(pid,0)",
                )
                .start()
        try {
            val pid = parent.inputStream.bufferedReader().readLine().toLong()
            assertTrue(ProcessHandle.of(pid).isPresent)
            stale(directory, root, pid)
            val opened = OwnedHostedEndpoint.open(directory, root, host)
            assertTrue(opened is Refinement.Refined, opened.toString())
            (opened as Refinement.Refined).value.close()
            assertTrue(parent.isAlive, "Reclamation must not signal the zombie's parent")
        } finally {
            parent.outputStream.bufferedWriter().use { it.write("reap\n") }
            assertEquals(0, parent.waitFor())
        }
    }

    @Test
    fun `dead matching endpoint is reclaimed under exclusive ownership`() = fixture { directory, root, host ->
        stale(directory, root, deadPid())
        val observations = mutableListOf<Pair<HostedEndpointStage, HostedEndpointOutcome>>()
        val opened =
            OwnedHostedEndpoint.open(
                directory = directory,
                root = root,
                host = host,
                observer = HostedEndpointObserver { stage, outcome -> observations += stage to outcome },
            )
        assertEquals(
            listOf(
                HostedEndpointStage.RECLAMATION_ADMISSION to HostedEndpointOutcome.STARTED,
                HostedEndpointStage.RECLAMATION_DESCRIPTOR to HostedEndpointOutcome.STARTED,
                HostedEndpointStage.RECLAMATION_DESCRIPTOR to HostedEndpointOutcome.COMPLETED,
                HostedEndpointStage.RECLAMATION_ADMISSION to HostedEndpointOutcome.COMPLETED,
                HostedEndpointStage.RECLAMATION_RETIREMENT to HostedEndpointOutcome.STARTED,
                HostedEndpointStage.RECLAMATION_RETIREMENT to HostedEndpointOutcome.COMPLETED,
            ),
            observations,
        )
        assertTrue(opened is Refinement.Refined, opened.toString())
        (opened as Refinement.Refined).value.close()
    }

    @Test
    fun `dead endpoint with retired catalog is reclaimed and observed`() = fixture { directory, root, host ->
        stale(directory, root, deadPid(), retiredOperations, 1, "kast.query.run.v1")
        val observations = mutableListOf<Pair<HostedEndpointStage, HostedEndpointOutcome>>()
        val opened =
            OwnedHostedEndpoint.open(
                directory,
                root,
                host,
                HostedEndpointObserver { stage, outcome -> observations += stage to outcome },
            )
        assertTrue(opened is Refinement.Refined, opened.toString())
        assertTrue(HostedEndpointStage.RECLAMATION_DESCRIPTOR to HostedEndpointOutcome.COMPLETED in observations)
        (opened as Refinement.Refined).value.close()
    }

    @Test
    fun `an endpoint without a descriptor is reclaimed when its lock is free`() {
        for (remains in listOf<(Path) -> Unit>({ Files.delete(it) }, { Files.write(it, byteArrayOf()) })) fixture {
            directory,
            root,
            host ->
            stale(directory, root, deadPid())
            remains(directory.resolve("endpoint.json"))
            val opened = OwnedHostedEndpoint.open(directory, root, host)
            assertTrue(opened is Refinement.Refined, opened.toString())
            (opened as Refinement.Refined).value.close()
        }
    }

    @Test
    fun `an endpoint without a descriptor stays while its owner holds the lock`() {
        for (content in listOf<ByteArray?>(null, byteArrayOf())) fixture { directory, root, host ->
            (OwnedHostedEndpoint.open(directory, root, host) as Refinement.Refined).value.use {
                val descriptor = directory.resolve("endpoint.json")
                Files.delete(descriptor)
                if (content != null) Files.write(descriptor, content)
                assertTrue(OwnedHostedEndpoint.open(directory, root, host) is Refinement.Rejected)
                assertTrue(Files.exists(directory.resolve("host.sock")))
                assertEquals(content != null, Files.exists(descriptor))
            }
        }
    }

    @Test
    fun `a retirement that stopped after the socket is completed`() = fixture { directory, root, host ->
        stale(directory, root, deadPid())
        Files.delete(directory.resolve("host.sock"))
        val opened = OwnedHostedEndpoint.open(directory, root, host)
        assertTrue(opened is Refinement.Refined, opened.toString())
        (opened as Refinement.Refined).value.close()
    }

    @Test
    fun `a dead endpoint that a permissive umask made is reclaimed`() = fixture { directory, root, host ->
        stale(directory, root, deadPid())
        Files.createFile(directory.resolve("owner.lock"))
        for (name in listOf("host.sock", "endpoint.json", "owner.lock")) Files.setPosixFilePermissions(
            directory.resolve(name),
            PosixFilePermissions.fromString("rw-rw-rw-"),
        )
        val opened = OwnedHostedEndpoint.open(directory, root, host)
        assertTrue(opened is Refinement.Refined, opened.toString())
        (opened as Refinement.Refined).value.close()
    }

    @Test
    fun `live owner endpoint remains untouched even without its lock`() = fixture { directory, root, host ->
        stale(directory, root, ProcessHandle.current().pid())
        val before = Files.readString(directory.resolve("endpoint.json"))
        assertEquals(
            Refinement.Rejected(HostedEndpointFailure.OWNERSHIP_CONFLICT),
            OwnedHostedEndpoint.open(directory, root, host),
        )
        assertEquals(before, Files.readString(directory.resolve("endpoint.json")))
        assertTrue(Files.exists(directory.resolve("host.sock")))
    }

    @Test
    fun `endpoint of a dead owner is reclaimed when a later process has its number`() =
        fixture { directory, root, host ->
            stale(directory, root, ProcessHandle.current().pid())
            val started = ProcessHandle.current().info().startInstant().orElseThrow()
            Files.setLastModifiedTime(directory.resolve("endpoint.json"), FileTime.from(started.minusSeconds(60)))
            val opened = OwnedHostedEndpoint.open(directory, root, host)
            assertTrue(opened is Refinement.Refined, opened.toString())
            (opened as Refinement.Refined).value.close()
        }

    @Test
    fun `wrong root and malformed descriptor preserve both artifacts`() {
        for (mutation in
            listOf<(String) -> String>(
                { it.replace("/workspace", "/different") },
                { it + "{}" },
                { it.replaceFirst("{", "{\"type\":\"KAST_IDE_ENDPOINT\",") },
            )) fixture { directory, root, host ->
            stale(directory, root, deadPid())
            val descriptor = directory.resolve("endpoint.json")
            val before = mutation(Files.readString(descriptor))
            Files.writeString(descriptor, before)
            val observations = mutableListOf<Pair<HostedEndpointStage, HostedEndpointOutcome>>()
            assertEquals(
                Refinement.Rejected(HostedEndpointFailure.OWNERSHIP_CONFLICT),
                OwnedHostedEndpoint.open(
                    directory,
                    root,
                    host,
                    HostedEndpointObserver { stage, outcome -> observations += stage to outcome },
                ),
            )
            assertEquals(before, Files.readString(descriptor))
            assertTrue(Files.exists(directory.resolve("host.sock")))
            assertTrue(HostedEndpointStage.RECLAMATION_DESCRIPTOR to HostedEndpointOutcome.REJECTED in observations)
        }
    }

    @Test
    fun `replacement after admission preserves socket and replacement descriptor`() = fixture { directory, root, host ->
        stale(directory, root, deadPid())
        val observations = mutableListOf<Pair<HostedEndpointStage, HostedEndpointOutcome>>()
        val observer = HostedEndpointObserver { stage, outcome ->
            observations += stage to outcome
            if (stage == HostedEndpointStage.RECLAMATION_RETIREMENT && outcome == HostedEndpointOutcome.STARTED) {
                Files.delete(directory.resolve("endpoint.json"))
                Files.writeString(directory.resolve("endpoint.json"), "replacement")
            }
        }
        assertEquals(
            Refinement.Rejected(HostedEndpointFailure.OWNERSHIP_CONFLICT),
            OwnedHostedEndpoint.open(directory, root, host, observer),
        )
        assertEquals("replacement", Files.readString(directory.resolve("endpoint.json")))
        assertTrue(Files.exists(directory.resolve("host.sock")))
        assertEquals(HostedEndpointStage.RECLAMATION_RETIREMENT to HostedEndpointOutcome.REJECTED, observations.last())
    }

    @Test
    fun `regular socket file and symlink cannot confer endpoint ownership`() {
        for (symlink in listOf(false, true)) fixture { directory, root, host ->
            stale(directory, root, deadPid())
            val socket = directory.resolve("host.sock")
            Files.delete(socket)
            if (symlink) Files.createSymbolicLink(socket, directory.resolve("endpoint.json"))
            else Files.writeString(socket, "not a socket")
            val before = Files.readString(directory.resolve("endpoint.json"))
            val observations = mutableListOf<Pair<HostedEndpointStage, HostedEndpointOutcome>>()
            val observer = HostedEndpointObserver { stage, outcome -> observations += stage to outcome }
            assertEquals(
                Refinement.Rejected(HostedEndpointFailure.OWNERSHIP_CONFLICT),
                OwnedHostedEndpoint.open(directory, root, host, observer),
            )
            assertEquals(before, Files.readString(directory.resolve("endpoint.json")))
            assertTrue(Files.exists(socket))
            assertEquals(
                HostedEndpointStage.RECLAMATION_ADMISSION to HostedEndpointOutcome.REJECTED,
                observations.last(),
            )
        }
    }

    private fun stale(
        directory: Path,
        root: CanonicalWorkspaceRoot,
        pid: Long,
        operations: List<String> = HostedEndpointCapabilities.operations,
        protocol: Int = HostedEndpointCapabilities.protocol,
        querySchema: String = HostedReadCapabilities.querySchema,
    ) {
        val socket = directory.resolve("host.sock")
        ServerSocketChannel.open(StandardProtocolFamily.UNIX).use { it.bind(UnixDomainSocketAddress.of(socket)) }
        Files.writeString(
            directory.resolve("endpoint.json"),
            Json { encodeDefaults = true }
                .encodeToString(
                    HostedEndpointDescriptorDocument.create(
                            root,
                            socket,
                            pid,
                            UUID.randomUUID().toString(),
                            HostedEndpointAdvertisement.SEMANTIC,
                        )
                        .copy(protocol = protocol, querySchema = querySchema, operations = operations)
                ),
        )
    }

    private val retiredOperations =
        listOf(
            "DESCRIBE",
            "QUERY_RUN",
            "SYMBOL_DISCOVER",
            "SYMBOL_INSPECT",
            "SOURCE_READ",
            "RELATION_READ",
            "TRAVERSAL_RUN",
            "DIAGNOSTIC_CHECK",
            "CHANGE_PLAN",
            "CHANGE_APPLY",
            "CHANGE_RECOVER",
            "CHANGE_RESTORE",
            "CHANGE_CLEANUP",
        )

    private fun deadPid(): Long {
        val process = ProcessBuilder("/usr/bin/true").start()
        assertEquals(0, process.waitFor())
        assertFalse(ProcessHandle.of(process.pid()).isPresent)
        return process.pid()
    }

    private fun fixture(block: (Path, CanonicalWorkspaceRoot, IdeReadHostLifetime) -> Unit) {
        val directory = Files.createTempDirectory(Path.of("/tmp").toRealPath(), "khr-")
        val root = (CanonicalWorkspaceRoot.fromCanonicalPath(Path.of("/workspace")) as Refinement.Refined).value
        try {
            block(directory, root, IdeReadHostLifetime.fromBoundary(UUID.randomUUID()))
        } finally {
            for (name in listOf("endpoint.json", "host.sock", "owner.lock")) Files.deleteIfExists(
                directory.resolve(name)
            )
            Files.delete(directory)
        }
    }
}
