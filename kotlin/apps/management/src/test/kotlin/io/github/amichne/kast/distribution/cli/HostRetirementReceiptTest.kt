package io.github.amichne.kast.distribution.cli

import io.github.amichne.kast.kernel.Refinement
import io.github.amichne.kast.protocol.contract.HostProgressRecord
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.StandardCopyOption.ATOMIC_MOVE
import java.nio.file.StandardCopyOption.REPLACE_EXISTING
import java.nio.file.attribute.FileTime
import java.nio.file.attribute.PosixFilePermissions
import java.util.UUID
import kotlinx.serialization.Serializable
import org.junit.jupiter.api.Assertions.assertArrayEquals
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNotEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

internal class HostRetirementReceiptTest : RetiredProfileLockFixture() {
    @Test
    fun `a legacy receipt cannot acquire ownership from progress during an empty stop`() {
        val owner = RetiredHostIdentity(exitedPid(), UUID.randomUUID().toString())
        restore(owner)
        Files.delete(lock)
        assertEquals(Refinement.Refined(Unit), store.recordRetirement(host))
        assertEquals(success(), stop { Refinement.Refined(Unit) })
        assertEquals(Refinement.Refined(Unit), admitContainerRetirement(host))
        assertTrue(Files.notExists(hostProofPath()))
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
        val _ = restoreRetiredMarker()
        val primary = host.directory.resolve("generation-retirement.json")
        val stale = hostProofPath()
        val original = Files.readAllBytes(stale)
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
        assertArrayEquals(original, Files.readAllBytes(stale))
        Files.delete(lock)
        Files.delete(host.state.resolve(HostProgressRecord.FILE_NAME))
        val owner = cleanStop()
        val fresh = hostProofPath()
        assertNotEquals(stale, fresh)
        Files.writeString(lock, owner.pid.toString())
        assertEquals(success(), stop { refused })
        assertEquals(Refinement.Refined(Unit), resumeContainerState(host))
        assertTrue(Files.notExists(fresh))
        assertArrayEquals(original, Files.readAllBytes(stale))
    }

    @Test
    fun `a touched generation receipt cannot reuse an optional Host proof`() {
        val _ = restoreRetiredMarker()
        val primary = host.directory.resolve("generation-retirement.json")
        val stamp = Files.getLastModifiedTime(primary)
        Files.setLastModifiedTime(primary, FileTime.fromMillis(stamp.toMillis() + 10_000))
        assertEquals(rejected(), stop { refused })
    }

    @Test
    fun `an invalid Host lifetime rejects recovery without throwing or blocking ordinary admission`() {
        val _ = restoreRetiredMarker()
        val receipt = recordedHost()
        val path = hostProofPath()
        Files.delete(path)
        val invalid = receipt.copy(retiredHost = receipt.retiredHost.copy(lifetime = "malformed"))
        writeContainerRecord(path, invalid)
        val original = Files.readAllBytes(path)
        assertEquals(refused, readRetiredHost(host))
        assertEquals(rejected(), stop { refused })
        assertEquals(Refinement.Refined(Unit), admitContainerRetirement(host))
        assertEquals(Refinement.Refined(Unit), resumeContainerState(host))
        assertArrayEquals(original, Files.readAllBytes(path))
    }

    @Test
    fun `a redirected side record grants no authority and never changes the target`() {
        val _ = restoreRetiredMarker()
        val path = hostProofPath()
        val evidence = Files.move(path, temporary.resolve("preserved"))
        val original = Files.readString(evidence)
        Files.createSymbolicLink(path, evidence)
        assertEquals(rejected(), stop { refused })
        assertEquals(Refinement.Refined(Unit), resumeContainerState(host))
        assertTrue(Files.isSymbolicLink(path))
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
    fun `unrelated private bytes survive resume empty stops and managed retirement`() {
        val legacy = host.directory.resolve("generation-retirement-host.json")
        val legacyBytes = foreignRecord(legacy)
        assertEquals(Refinement.Refined(Unit), resumeContainerState(host))
        assertEquals(success(), stop { Refinement.Refined(Unit) })
        val path = hostProofPath()
        val original = foreignRecord(path)
        val key = retirementFileKey(path)
        assertEquals(success(), stop { Refinement.Refined(Unit) })
        assertEquals(
            Refinement.Refined(Unit),
            retireManagedWorkspaces(store, { Refinement.Refined(Unit) }) { Refinement.Refined(Unit) },
        )
        assertEquals(Refinement.Refined(Unit), resumeContainerState(host))
        assertArrayEquals(original, Files.readAllBytes(path))
        assertEquals(key, retirementFileKey(path))
        assertArrayEquals(legacyBytes, Files.readAllBytes(legacy))
    }

    @Test
    fun `publishing an observed Host cannot overwrite a private file at the destination`() {
        val owner = cleanStop()
        val path = hostProofPath()
        Files.delete(path)
        val original = foreignRecord(path)
        val key = retirementFileKey(path)
        recordRetiredHost(host, RetiringHost.Observed(host, owner))
        assertEquals(Refinement.Refined(Unit), admitContainerRetirement(host))
        assertArrayEquals(original, Files.readAllBytes(path))
        assertEquals(key, retirementFileKey(path))
        Files.list(host.directory).use { paths ->
            assertTrue(paths.noneMatch { it.fileName.toString().startsWith(".retirement-host-") })
        }
        Files.writeString(lock, owner.pid.toString())
        assertEquals(rejected(), stop { refused })
    }

    @Test
    fun `a typed orphan survives resume and a new retirement without granting authority`() {
        val retired = cleanStop()
        val stale = hostProofPath()
        val original = Files.readAllBytes(stale)
        Files.move(host.directory.resolve("generation-retirement.json"), temporary.resolve("preserved"))
        assertEquals(Refinement.Refined(Unit), resumeContainerState(host))
        assertArrayEquals(original, Files.readAllBytes(stale))
        assertEquals(success(), stop { Refinement.Refined(Unit) })
        assertArrayEquals(original, Files.readAllBytes(stale))
        assertEquals(refused, readRetiredHost(host))
        Files.writeString(lock, retired.pid.toString())
        assertEquals(rejected(), stop { refused })
    }

    @Test
    fun `a new proven Host replaces evidence only while the old primary still matches`() {
        val previous = cleanStop()
        val proof = hostProofPath()
        Files.delete(host.state.resolve(HostProgressRecord.FILE_NAME))
        val current = cleanStop()
        assertNotEquals(previous, current)
        assertNotEquals(proof, hostProofPath())
        assertTrue(Files.notExists(proof))
        Files.writeString(lock, current.pid.toString())
        assertEquals(success(), stop { refused })
    }

    @Test
    fun `a generation change consumes matching evidence before replacing the generation`() {
        val _ = cleanStop()
        val proof = hostProofPath()
        val runtime = containerRuntimeFixture(store, "new Host")
        val current = store.rebuildRetiredGeneration(host, runtime) as Refinement.Refined
        assertTrue(Files.notExists(proof))
        assertEquals(Refinement.Refined(Unit), resumeContainerState(current.value))
    }

    @Test
    fun `a generation change leaves unrecognized private bytes intact`() {
        assertEquals(success(), stop { Refinement.Refined(Unit) })
        val path = hostProofPath()
        val original = foreignRecord(path)
        val runtime = containerRuntimeFixture(store, "new Host")
        val current = store.rebuildRetiredGeneration(host, runtime) as Refinement.Refined
        assertEquals(Refinement.Refined(Unit), resumeContainerState(current.value))
        assertArrayEquals(original, Files.readAllBytes(path))
    }

    @Test
    fun `unrecognized evidence prevents opportunistic reclamation of a vanished workspace`() {
        assertEquals(success(), stop { Refinement.Refined(Unit) })
        val path = hostProofPath()
        val original = foreignRecord(path)
        Files.delete(host.workspace.resolve("settings.gradle.kts"))
        Files.delete(host.workspace)
        reclaimVanishedWorkspaces(store)
        assertArrayEquals(original, Files.readAllBytes(path))
        assertTrue(Files.notExists(store.containers.resolve(".removing-${host.id.text}.json")))
    }

    private fun foreignRecord(path: Path): ByteArray {
        val bytes = "unrelated private data".encodeToByteArray()
        Files.write(path, bytes)
        Files.setPosixFilePermissions(path, PosixFilePermissions.fromString("rw-------"))
        return bytes
    }
}
