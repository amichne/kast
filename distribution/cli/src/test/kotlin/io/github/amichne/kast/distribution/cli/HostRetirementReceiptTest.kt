package io.github.amichne.kast.distribution.cli

import io.github.amichne.kast.kernel.Refinement
import io.github.amichne.kast.protocol.contract.HostProgressRecord
import java.nio.file.Files
import java.nio.file.StandardCopyOption.ATOMIC_MOVE
import java.nio.file.StandardCopyOption.REPLACE_EXISTING
import java.nio.file.attribute.FileTime
import java.util.UUID
import kotlinx.serialization.Serializable
import org.junit.jupiter.api.Assertions.assertEquals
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
}
