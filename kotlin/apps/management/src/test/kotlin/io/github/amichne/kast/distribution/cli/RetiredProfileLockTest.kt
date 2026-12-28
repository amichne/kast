package io.github.amichne.kast.distribution.cli

import io.github.amichne.kast.kernel.Refinement
import io.github.amichne.kast.protocol.contract.HostProgressRecord
import java.nio.channels.FileChannel
import java.nio.file.Files
import java.nio.file.StandardOpenOption.WRITE
import java.nio.file.attribute.PosixFilePermissions
import java.util.UUID
import kotlinx.serialization.encodeToString
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

internal class RetiredProfileLockTest : RetiredProfileLockFixture() {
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
    fun `retirement cannot reclaim a vanished root while a recovered marker remains`() {
        val retired = restoreRetiredMarker()
        Files.delete(host.workspace.resolve("settings.gradle.kts"))
        Files.delete(host.workspace)
        val proof = hostProofPath()
        val result =
            retireAdmittedProduct(store, { Refinement.Refined(Unit) }, { LifecycleEffect.Completed }) { _, _ ->
                refused
            }
        assertEquals(Refinement.Refined(Unit), result)
        assertEquals(retired.pid.toString(), Files.readString(lock))
        assertEquals(retired, recordedHost().retiredHost)
        assertTrue(Files.exists(proof))
        assertTrue(Files.notExists(store.containers.resolve(".removing-${host.id.text}.json")))
        Files.delete(lock)
        reclaimVanishedWorkspaces(store)
        assertTrue(Files.notExists(host.directory))
    }

    @Test
    fun `a pending reclamation must recheck the attached profile before detaching it`() {
        val _ = cleanStop()
        val proof = captureRemoval(store, host)
        val journal = store.containers.resolve(".removing-${host.id.text}.json")
        writeContainerRecord(journal, WorkspaceReclamation(host.workspace.toString(), proof))
        Files.delete(host.workspace.resolve("settings.gradle.kts"))
        Files.delete(host.workspace)
        Files.writeString(lock, "unproven")
        reclaimVanishedWorkspaces(store)
        assertEquals("unproven", Files.readString(lock))
        assertTrue(Files.exists(journal))
        Files.delete(lock)
        reclaimVanishedWorkspaces(store)
        assertTrue(Files.notExists(journal))
        assertTrue(Files.notExists(host.directory))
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
        val _ = restoreRetiredMarker()
        fun scoped() =
            workspaceStopOutcome(
                stopManagedWorkspaces(store, WorkspaceScope.Explicit(host.workspace), temporary) {
                    assertEquals(host.id, it.id)
                    refused
                }
            )
        assertEquals(success(), scoped())
        val proof = hostProofPath()
        assertEquals(Refinement.Refined(Unit), resumeContainerState(host))
        assertTrue(Files.notExists(proof))
        assertEquals(rejected(), scoped())
        assertTrue(Files.notExists(other.directory.resolve("generation-retirement.json")))
        assertEquals("other", Files.readString(retained))
        assertEquals(config, Files.readString(other.configuration))
    }

    @Test
    fun `umask defaults work under a private home and private endpoint namespace without changing modes`() {
        val _ = restoreRetiredMarker()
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
    fun `every endpoint namespace family and target must remain private`() {
        val _ = restoreRetiredMarker()
        val readable = PosixFilePermissions.fromString("rwxr-xr-x")
        for (path in listOf(namespace, lifecycle.parent, lifecycle, semantic.parent, semantic)) {
            Files.setPosixFilePermissions(path, readable)
            assertEquals(rejected(), stop { refused }, path.toString())
            assertEquals(readable, Files.getPosixFilePermissions(path))
            Files.setPosixFilePermissions(path, containerDirectoryMode)
        }
        assertEquals(success(), stop { refused })
    }

    @Test
    fun `a missing endpoint namespace cannot be recreated as ownership evidence`() {
        val _ = restoreRetiredMarker()
        assertTrue(namespace.toFile().deleteRecursively())
        assertEquals(rejected(), stop { refused })
        assertTrue(Files.notExists(namespace))
    }

    @Test
    fun `a live or reused PID is protected even if a retirement receipt remains`() {
        val current = ProcessHandle.current()
        val reused = RetiredHostIdentity(current.pid(), UUID.randomUUID().toString())
        val _ = cleanStop()
        val receipt = recordedHost()
        Files.delete(host.state.resolve(HostProgressRecord.FILE_NAME))
        restore(reused)
        Files.delete(hostProofPath())
        writeContainerRecord(hostProofPath(), receipt.copy(retiredHost = reused))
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
        val _ = restoreRetiredMarker()
        fun evidence(): List<ContainerProgress> {
            val stages = mutableListOf<ContainerProgress>()
            val _ = settleWorkspaceHost(host, refused) { stage, outcome -> stages += ContainerProgress(stage, outcome) }
            return stages
        }
        val start = ContainerProgress(ContainerStage.PROFILE_LOCK_RECOVERY, ContainerStageOutcome.STARTED)
        val complete = start.copy(outcome = ContainerStageOutcome.COMPLETED)
        // Without a valid receipt, the exit proof runs and also rejects: this marker has no IDE socket record.
        val exitStart = ContainerProgress(ContainerStage.PROFILE_LOCK_EXIT_PROOF, ContainerStageOutcome.STARTED)
        val exitRejected = exitStart.copy(outcome = ContainerStageOutcome.REJECTED)
        val rejected = listOf(start, exitStart, exitRejected, start.copy(outcome = ContainerStageOutcome.REJECTED))
        assertEquals(listOf(start, complete), evidence())
        val linked = Files.createLink(lock.resolveSibling("duplicate"), lock)
        assertEquals(rejected, evidence())
        Files.delete(linked)
        Files.setPosixFilePermissions(lock, PosixFilePermissions.fromString("rw-rw-r--"))
        assertEquals(rejected, evidence())
        assertTrue(
            workspaceStopFailure(ContainerFailure.PROFILE_LOCK_UNPROVEN, WorkspaceScope.All)
                .contains("kast stop --workspace PATH")
        )
    }

    @Test
    fun `a mismatched generation receipt cannot authorize recovery`() {
        val _ = restoreRetiredMarker()
        val receipt = host.directory.resolve("generation-retirement.json")
        Files.delete(receipt)
        writeContainerRecord(receipt, retirementBinding(host).copy(generationRecordSha256 = "f".repeat(64)))
        assertEquals(rejected(), stop { refused })
    }

    @Test
    fun `unreadable ownership or a different marker cannot be reconciled with Host progress`() {
        val _ = restoreRetiredMarker()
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
    fun `an unfinished edit keeps its name and is no reason to recover the lock`() {
        val code = ServiceFailureCode("EDIT_UNFINISHED")
        val report = containerJson.encodeToString<ServiceRejection>(ServiceRejection.Host(code))
        assertEquals(ContainerFailure.EDIT_UNFINISHED, shutdownFailure(64, report))
        val rejected = Refinement.Rejected(ContainerFailure.EDIT_UNFINISHED)
        assertEquals(rejected, settleWorkspaceHost(host, rejected))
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
        val _ = restoreRetiredMarker()
        val rejected = Refinement.Rejected(ContainerFailure.SHUTDOWN_FAILED)
        assertEquals(rejected, settleWorkspaceHost(host, rejected))
    }
}
