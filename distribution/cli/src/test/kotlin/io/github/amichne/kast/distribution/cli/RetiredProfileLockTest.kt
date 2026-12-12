package io.github.amichne.kast.distribution.cli

import io.github.amichne.kast.distribution.contract.HostedEndpointPaths
import io.github.amichne.kast.distribution.managed.SelectedIdeInstallation
import io.github.amichne.kast.distribution.managed.SelectedIdeLaunch
import io.github.amichne.kast.kernel.Refinement
import io.github.amichne.kast.protocol.contract.HostIndexProgress
import io.github.amichne.kast.protocol.contract.HostModelActivity
import io.github.amichne.kast.protocol.contract.HostPreparationProgress
import io.github.amichne.kast.protocol.contract.HostProgressRecord
import java.nio.channels.FileChannel
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.StandardCopyOption.ATOMIC_MOVE
import java.nio.file.StandardCopyOption.REPLACE_EXISTING
import java.nio.file.StandardOpenOption.WRITE
import java.nio.file.attribute.FileTime
import java.nio.file.attribute.PosixFilePermissions
import java.util.UUID
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir

class RetiredProfileLockTest {
    @TempDir lateinit var temporary: Path
    private lateinit var store: ContainerStore
    private lateinit var host: AdmittedContainer
    private lateinit var lock: Path
    private lateinit var namespace: Path
    private lateinit var lifecycle: Path
    private lateinit var semantic: Path
    private val refused = Refinement.Rejected(ContainerFailure.PROFILE_LOCK_UNPROVEN)

    @BeforeEach
    fun privateWorkspace() {
        store =
            ContainerStore(
                temporary.toRealPath().resolve("store"),
                (ContainerPlatform.current() as Refinement.Refined).value,
            )
        host =
            (store.create(
                    ContainerCommand.Create("workspace", null, null, false),
                    Files.createDirectory(temporary.resolve("workspace")),
                    containerRuntimeFixture(store, launcher = Files.readAllBytes(Path.of("/bin/cat"))),
                ) as Refinement.Refined)
                .value
        val plugins = (selectedContainerPlugins(host) as Refinement.Refined).value
        Files.writeString(host.workspace.resolve("settings.gradle.kts"), "")
        lock = plugins.parent.resolve(".lock")
        val privateDirectory = PosixFilePermissions.asFileAttribute(containerDirectoryMode)
        namespace = Files.createDirectory(HostedEndpointPaths.root(host.home), privateDirectory)
        lifecycle =
            HostedEndpointPaths.directory(host.home, HostedEndpointPaths.Family.LIFECYCLE, host.runtime.home.toString())
        semantic =
            HostedEndpointPaths.directory(host.home, HostedEndpointPaths.Family.SEMANTIC, host.workspace.toString())
        for (endpoint in listOf(lifecycle, semantic)) {
            Files.createDirectories(endpoint, privateDirectory)
            Files.createFile(endpoint.resolve("owner.lock"))
        }
    }

    @AfterEach
    fun removePrivateEndpoints() {
        if (::namespace.isInitialized) assertTrue(namespace.toFile().deleteRecursively())
    }

    @Test
    fun `a restored lock after a clean stop admits repeated stop and repair without changing the profile`() {
        val retired = cleanStop()
        val saved = retired.pid.toString()
        assertEquals(
            ApplicationHostFailure.DESCRIPTOR_ABSENT.name,
            readWorkspaceApplicationHost(host).observation.reason,
        )
        assertEquals(success(), stop { Refinement.Refined(Unit) })
        assertEquals(retired, recordedHost().retiredHost)
        Files.writeString(lock, saved)
        val evidence = Files.writeString(host.state.resolve("retained-change"), "preserve")
        val config = Files.readString(host.configuration)
        assertEquals(
            ApplicationHostFailure.PROFILE_LOCK_PRESENT.name,
            readWorkspaceApplicationHost(host).observation.reason,
        )
        assertEquals(success(), stop { refused })
        assertEquals(success(), stop { refused })
        var coordinatorRetired = false
        val result =
            retireAdmittedProduct(
                store,
                { Refinement.Refined(Unit) },
                {
                    coordinatorRetired = true
                    LifecycleEffect.Completed
                },
            ) { _, _ ->
                refused
            }
        assertEquals(Refinement.Refined(Unit), result)
        assertTrue(coordinatorRetired)
        assertEquals(retired, recordedHost().retiredHost)
        assertEquals(saved, Files.readString(lock))
        assertEquals("preserve", Files.readString(evidence))
        assertEquals(config, Files.readString(host.configuration))
        assertFalse(ideStopped(host))
    }

    @Test
    fun `scoped recovery leaves a second Host untouched and cannot survive a new request`() {
        val other =
            (store.create(
                    ContainerCommand.Create("other", null, null, false),
                    Files.createDirectory(temporary.resolve("other")),
                    host.runtime,
                ) as Refinement.Refined)
                .value
        val retained = Files.writeString(other.state.resolve("retained-change"), "other")
        val config = Files.readString(other.configuration)
        restoreRetiredMarker()
        fun scoped() =
            workspaceStopOutcome(
                stopManagedWorkspaces(store, WorkspaceScope.Explicit(host.workspace), temporary) {
                    assertEquals(host.id, it.id)
                    refused
                }
            )
        assertEquals(success(), scoped())
        assertEquals(Refinement.Refined(Unit), resumeContainerState(host))
        assertTrue(Files.notExists(host.hostRetirement))
        assertEquals(rejected(), scoped())
        assertTrue(Files.notExists(other.directory.resolve("generation-retirement.json")))
        assertEquals("other", Files.readString(retained))
        assertEquals(config, Files.readString(other.configuration))
    }

    @Test
    fun `a legacy receipt cannot acquire ownership from progress during an empty stop`() {
        val owner = RetiredHostIdentity(exitedPid(), UUID.randomUUID().toString())
        restore(owner)
        Files.delete(lock)
        assertEquals(Refinement.Refined(Unit), store.recordRetirement(host))
        assertEquals(success(), stop { Refinement.Refined(Unit) })
        assertEquals(Refinement.Refined(Unit), admitContainerRetirement(host))
        assertTrue(Files.notExists(host.hostRetirement))
        Files.writeString(lock, owner.pid.toString())
        assertEquals(rejected(), stop { refused })
    }

    @Serializable
    private data class LegacyRetirement(
        val workspaceRecordSha256: String,
        val generationRecordSha256: String,
        val schemaVersion: Int,
    )

    @Test
    fun `the strict version one reader can reopen a stopped workspace but a byte identical rewrite loses proof`() {
        restoreRetiredMarker()
        val primary = host.directory.resolve("generation-retirement.json")
        val bytes = Files.readString(primary)
        val legacy = containerJson.decodeFromString<LegacyRetirement>(bytes)
        assertEquals(1, legacy.schemaVersion)
        assertEquals(sha256(host.directory.resolve("container.json")), legacy.workspaceRecordSha256)
        assertEquals(sha256(host.directory.resolve("generation.json")), legacy.generationRecordSha256)
        val replacement = host.directory.resolve("legacy-replacement")
        writeContainerRecord(replacement, legacy)
        Files.move(replacement, primary, ATOMIC_MOVE, REPLACE_EXISTING)
        assertEquals(bytes, Files.readString(primary))
        assertEquals(Refinement.Refined(Unit), admitContainerRetirement(host))
        assertEquals(rejected(), stop { refused })
        assertEquals(Refinement.Refined(Unit), resumeContainerState(host))
        assertTrue(Files.notExists(host.hostRetirement))
    }

    @Test
    fun `a touched generation receipt cannot reuse an optional Host proof`() {
        restoreRetiredMarker()
        val primary = host.directory.resolve("generation-retirement.json")
        val stamp = Files.getLastModifiedTime(primary)
        Files.setLastModifiedTime(primary, FileTime.fromMillis(stamp.toMillis() + 10_000))
        assertEquals(rejected(), stop { refused })
    }

    @Test
    fun `an invalid Host lifetime rejects recovery without throwing or blocking ordinary admission`() {
        restoreRetiredMarker()
        val receipt = recordedHost()
        Files.delete(host.hostRetirement)
        val invalid = receipt.copy(retiredHost = receipt.retiredHost.copy(lifetime = "malformed"))
        writeContainerRecord(host.hostRetirement, invalid)
        assertEquals(refused, readRetiredHost(host))
        assertEquals(rejected(), stop { refused })
        assertEquals(Refinement.Refined(Unit), admitContainerRetirement(host))
        assertEquals(Refinement.Refined(Unit), resumeContainerState(host))
    }

    @Test
    fun `a redirected side record grants no authority and never changes the target`() {
        restoreRetiredMarker()
        val evidence = Files.move(host.hostRetirement, temporary.resolve("preserved"))
        val original = Files.readString(evidence)
        Files.createSymbolicLink(host.hostRetirement, evidence)
        assertEquals(rejected(), stop { refused })
        assertEquals(Refinement.Refined(Unit), resumeContainerState(host))
        assertTrue(Files.isSymbolicLink(host.hostRetirement))
        assertEquals(original, Files.readString(evidence))
    }

    @Test
    fun `a different lifetime cannot reuse the retired PID`() {
        val retired = restoreRetiredMarker()
        Files.delete(host.state.resolve(HostProgressRecord.FILE_NAME))
        restore(retired.copy(lifetime = UUID.randomUUID().toString()))
        assertEquals(rejected(), stop { refused })
        assertEquals(retired, recordedHost().retiredHost)
    }

    @Test
    fun `a copied progress and marker pair cannot claim another workspace's retirement`() {
        val retired = cleanStop()
        val other =
            (store.create(
                    ContainerCommand.Create("other", null, null, false),
                    Files.createDirectory(temporary.resolve("other")),
                    host.runtime,
                ) as Refinement.Refined)
                .value
        val otherLock = (selectedContainerPlugins(other) as Refinement.Refined).value.parent.resolve(".lock")
        val foreign = RetiredHostIdentity(exitedPid(), UUID.randomUUID().toString())
        Files.writeString(otherLock, foreign.pid.toString())
        val otherProgress = other.state.resolve(HostProgressRecord.FILE_NAME)
        writeContainerRecord(otherProgress, progress(foreign))
        Files.copy(otherLock, lock)
        val destination = host.state.resolve(HostProgressRecord.FILE_NAME)
        Files.delete(destination)
        Files.copy(otherProgress, destination)
        val result = stopManagedWorkspaces(store, WorkspaceScope.Explicit(host.workspace), temporary) { refused }
        assertEquals(rejected(), workspaceStopOutcome(result))
        assertEquals(retired, recordedHost().retiredHost)
        assertEquals(foreign.pid.toString(), Files.readString(lock))
    }

    @Test
    fun `umask defaults work under a private home and private endpoint namespace without changing modes`() {
        restoreRetiredMarker()
        val profile = lock.parent
        val owner = semantic.resolve("owner.lock")
        val directoryMode = PosixFilePermissions.fromString("rwxr-xr-x")
        val fileMode = PosixFilePermissions.fromString("rw-r--r--")
        Files.setPosixFilePermissions(profile, directoryMode)
        Files.setPosixFilePermissions(owner, fileMode)
        Files.setPosixFilePermissions(lock, fileMode)
        assertEquals(success(), stop { refused })
        assertEquals(directoryMode, Files.getPosixFilePermissions(profile))
        assertEquals(fileMode, Files.getPosixFilePermissions(owner))
        assertEquals(fileMode, Files.getPosixFilePermissions(lock))
        for (path in listOf(profile, profile.parent, host.home, namespace, semantic.parent, owner)) {
            val original = Files.getPosixFilePermissions(path)
            val exposed = PosixFilePermissions.fromString(if (path == owner) "rw-rw-r--" else "rwxrwxr-x")
            Files.setPosixFilePermissions(path, exposed)
            assertEquals(rejected(), stop { refused }, path.toString())
            assertEquals(exposed, Files.getPosixFilePermissions(path))
            Files.setPosixFilePermissions(path, original)
        }
    }

    @Test
    fun `a missing endpoint namespace cannot be recreated as ownership evidence`() {
        restoreRetiredMarker()
        assertTrue(namespace.toFile().deleteRecursively())
        assertEquals(rejected(), stop { refused })
        assertTrue(Files.notExists(namespace))
    }

    @Test
    fun `a live or reused PID is protected even if a retirement receipt remains`() {
        val current = ProcessHandle.current()
        val reused = RetiredHostIdentity(current.pid(), UUID.randomUUID().toString())
        cleanStop()
        val receipt = recordedHost()
        Files.delete(host.state.resolve(HostProgressRecord.FILE_NAME))
        restore(reused)
        Files.delete(host.hostRetirement)
        writeContainerRecord(host.hostRetirement, receipt.copy(retiredHost = reused))
        assertEquals(rejected(), stop { refused })
        assertTrue(current.isAlive)
        assertEquals(current.pid().toString(), Files.readString(lock))
    }

    @Test
    fun `an absent PID alone never authorizes a stop or upgrade`() {
        val pid = exitedPid()
        restore(RetiredHostIdentity(pid, UUID.randomUUID().toString()))
        assertEquals(rejected(), stop { refused })
        val result =
            retireAdmittedProduct(
                store,
                { Refinement.Refined(Unit) },
                { error("unexpected coordinator retirement") },
            ) { _, _ ->
                refused
            }
        assertEquals(
            Refinement.Rejected(
                ManagedRetirementRejection.Host(host.workspace.toString(), ContainerFailure.PROFILE_LOCK_UNPROVEN, null)
            ),
            result,
        )
        assertTrue(Files.notExists(host.directory.resolve("generation-retirement.json")))
        assertEquals(pid.toString(), Files.readString(lock))
    }

    @Test
    fun `only a private unique marker with retirement proof yields completed recovery`() {
        restoreRetiredMarker()
        fun evidence(): List<ContainerProgress> {
            val stages = mutableListOf<ContainerProgress>()
            settleWorkspaceHost(host, refused) { stage, outcome -> stages += ContainerProgress(stage, outcome) }
            return stages
        }
        val start = ContainerProgress(ContainerStage.PROFILE_LOCK_RECOVERY, ContainerStageOutcome.STARTED)
        val complete = start.copy(outcome = ContainerStageOutcome.COMPLETED)
        val rejected = start.copy(outcome = ContainerStageOutcome.REJECTED)
        assertEquals(listOf(start, complete), evidence())
        val linked = Files.createLink(lock.resolveSibling("duplicate"), lock)
        assertEquals(listOf(start, rejected), evidence())
        Files.delete(linked)
        Files.setPosixFilePermissions(lock, PosixFilePermissions.fromString("rw-rw-r--"))
        assertEquals(listOf(start, rejected), evidence())
        assertTrue(
            workspaceStopFailure(ContainerFailure.PROFILE_LOCK_UNPROVEN, WorkspaceScope.All)
                .contains("kast stop --workspace PATH")
        )
    }

    @Test
    fun `a mismatched generation receipt cannot authorize recovery`() {
        restoreRetiredMarker()
        val receipt = host.directory.resolve("generation-retirement.json")
        Files.delete(receipt)
        writeContainerRecord(receipt, retirementBinding(host).copy(generationRecordSha256 = "f".repeat(64)))
        assertEquals(rejected(), stop { refused })
    }

    @Test
    fun `unreadable ownership or a different marker cannot be reconciled with Host progress`() {
        restoreRetiredMarker()
        for (invalid in listOf("", "-1", "42\n", "1".repeat(128), exitedPid().toString())) {
            Files.writeString(lock, invalid)
            assertEquals(rejected(), stop { refused })
            assertEquals(invalid, Files.readString(lock))
        }
        val original = Files.move(lock, lock.resolveSibling("original"))
        Files.createSymbolicLink(lock, original)
        assertEquals(rejected(), stop { refused })
        assertTrue(Files.isSymbolicLink(lock))
    }

    @Test
    fun `a held endpoint lease or any remaining endpoint artifact prevents recovery`() {
        val pid = restoreRetiredMarker().pid
        for (endpoint in listOf(lifecycle, semantic)) {
            FileChannel.open(endpoint.resolve("owner.lock"), WRITE).use { channel ->
                channel.lock().use { assertEquals(rejected(), stop { refused }) }
            }
            for (name in listOf("endpoint.json", "host.sock")) {
                val retained = Files.writeString(endpoint.resolve(name), "unverified")
                assertEquals(rejected(), stop { refused })
                assertEquals("unverified", Files.readString(retained))
                Files.delete(retained)
            }
        }
        Files.writeString(host.state.resolve("system/.port"), "unverified")
        assertEquals(rejected(), stop { refused })
        assertEquals(pid.toString(), Files.readString(lock))
    }

    @Test
    fun `only the service's explicit lock rejection can invoke recovery`() {
        val code = ServiceFailureCode("PROFILE_LOCK_UNPROVEN")
        val report = containerJson.encodeToString<ServiceRejection>(ServiceRejection.Host(code))
        assertEquals(ContainerFailure.PROFILE_LOCK_UNPROVEN, shutdownFailure(64, report))
        assertEquals(ContainerFailure.SHUTDOWN_FAILED, shutdownFailure(1, report))
        val coordinator = containerJson.encodeToString<ServiceRejection>(ServiceRejection.Coordinator(code))
        assertEquals(ContainerFailure.SHUTDOWN_FAILED, shutdownFailure(64, coordinator))
        assertEquals(ContainerFailure.SHUTDOWN_FAILED, shutdownFailure(64, null))
        restoreRetiredMarker()
        val rejected = Refinement.Rejected(ContainerFailure.SHUTDOWN_FAILED)
        assertEquals(rejected, settleWorkspaceHost(host, rejected))
    }

    private fun stop(retire: (AdmittedContainer) -> Refinement<Unit, ContainerFailure>) =
        workspaceStopOutcome(stopManagedWorkspaces(store, WorkspaceScope.All, temporary, retire))

    private fun success() = WorkspaceStopOutcome.Stopped(listOf(host.workspace.toString()))

    private fun rejected() =
        WorkspaceStopOutcome.Incomplete(
            ContainerFailure.PROFILE_LOCK_UNPROVEN,
            listOf(WorkspaceHostStop.Rejected(host.workspace.toString(), ContainerFailure.PROFILE_LOCK_UNPROVEN)),
        )

    private fun exitedPid(): Long {
        val child = ProcessBuilder("/bin/true").start()
        assertEquals(0, child.waitFor())
        return child.pid()
    }

    private fun restore(owner: RetiredHostIdentity) {
        Files.writeString(lock, owner.pid.toString())
        writeContainerRecord(host.state.resolve(HostProgressRecord.FILE_NAME), progress(owner))
    }

    private fun progress(owner: RetiredHostIdentity) =
        HostProgressRecord(
            owner.lifetime,
            owner.pid,
            HostPreparationProgress.Ready,
            HostModelActivity.IDLE,
            HostIndexProgress.NoProject,
            1,
        )

    private fun recordedHost(): HostRetirementReceipt {
        assertEquals(Refinement.Refined(Unit), admitContainerRetirement(host))
        val receipt = (readRetiredHost(host) as Refinement.Refined).value
        assertEquals(retirementBinding(host), receipt.generation)
        assertEquals(1, receipt.schemaVersion)
        return receipt
    }

    private fun restoreRetiredMarker(): RetiredHostIdentity =
        cleanStop().also { Files.writeString(lock, it.pid.toString()) }

    /** The fixture launcher reads until EOF. Real process admission precedes its controlled exit. */
    private fun cleanStop(): RetiredHostIdentity {
        val launch = SelectedIdeInstallation.resolve(host.runtime.home) as SelectedIdeLaunch.Resolved
        val child = ProcessBuilder(launch.executable).start()
        try {
            val owner = RetiredHostIdentity(child.pid(), UUID.randomUUID().toString())
            restore(owner)
            val descriptor = lifecycle.resolve("endpoint.json")
            writeContainerRecord(descriptor, advertisement(owner, child.info().startInstant().get().toEpochMilli()))
            val result =
                stopManagedWorkspaces(store, WorkspaceScope.Explicit(host.workspace), temporary) {
                    assertEquals(host.id, it.id)
                    child.outputStream.close()
                    assertEquals(0, child.waitFor())
                    Files.delete(descriptor)
                    Files.delete(lock)
                    Refinement.Refined(Unit)
                }
            assertEquals(success(), workspaceStopOutcome(result))
            assertEquals(owner, recordedHost().retiredHost)
            return owner
        } finally {
            child.outputStream.close()
            child.waitFor()
        }
    }

    private fun advertisement(owner: RetiredHostIdentity, started: Long) =
        ApplicationEndpointDocument(
            "KAST_IDE_ENDPOINT",
            3,
            host.runtime.home.toString(),
            lifecycle.resolve("host.sock").toString(),
            owner.pid,
            owner.lifetime,
            "kast.workspace.lifecycle.v2",
            listOf("WORKSPACE_LIFECYCLE"),
            LoadedApplicationHost(
                ApplicationRuntimeIdentity(
                    host.runtime.home.toString(),
                    lock.parent.toString(),
                    owner.pid,
                    started,
                    owner.lifetime,
                    ApplicationHostBuild("9.8.7", "a".repeat(40), "b".repeat(40)),
                ),
                ApplicationHostCompatibility(
                    "263.1.1",
                    "263.1.1-IJ",
                    "9.8.7",
                    ApplicationHostedContract(
                        "HOSTED_CONTRACT",
                        "kast.ide-hosted.runtime.v1",
                        "sha256:" + "c".repeat(64),
                        "sha256:" + "d".repeat(64),
                        listOf("query.run"),
                    ),
                ),
            ),
        )
}
