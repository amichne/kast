package io.github.amichne.kast.distribution.cli

import io.github.amichne.kast.kernel.Refinement
import java.nio.channels.FileChannel
import java.nio.channels.FileLock
import java.nio.channels.OverlappingFileLockException
import java.nio.file.Files
import java.nio.file.LinkOption.NOFOLLOW_LINKS
import java.nio.file.Path
import java.nio.file.StandardOpenOption

/** The files of the snapshot slots under [root]. Only a complete slot is readable, and its lock guards each change. */
internal class WorkspaceSeedSnapshotFiles(private val root: Path) {
    fun read(slot: String): WorkspaceSeedSnapshotRecord? {
        val snapshot = root.resolve(slot)
        if (Files.notExists(snapshot, NOFOLLOW_LINKS)) return null
        if (admitPrivateContainerDirectory(snapshot) is Refinement.Rejected) return null
        val system = snapshot.resolve("system")
        if (admitPrivateContainerDirectory(system) is Refinement.Rejected) return null
        if (!WORKSPACE_SEED_STORAGE.all { Files.isDirectory(system.resolve(it), NOFOLLOW_LINKS) }) return null
        return when (
            val record =
                readContainerRecord<WorkspaceSeedSnapshotRecord>(
                    snapshot.resolve(WorkspaceSeedSnapshotSlots.SNAPSHOT_RECORD)
                )
        ) {
            is Refinement.Rejected -> null
            is Refinement.Refined ->
                record.value.takeIf { saved ->
                    saved.schemaVersion == WorkspaceSeedSnapshotRecord.SCHEMA_VERSION &&
                        ContainerId.parse(saved.donor) is Refinement.Refined
                }
        }
    }

    /** Nonblocking: capture and seeding never wait for each other. A contended lock yields null. */
    fun <T : Any> withLock(
        key: String,
        action: () -> Refinement<T?, ContainerFailure>,
    ): Refinement<T?, ContainerFailure> {
        val owned = privateContainerDirectory(root)
        if (owned is Refinement.Rejected) return owned
        val file = root.resolve("$key.lock")
        return FileChannel.open(file, StandardOpenOption.CREATE, StandardOpenOption.WRITE).use { channel ->
            freeLock(channel)?.use { action() } ?: Refinement.Refined(null)
        }
    }

    private fun freeLock(channel: FileChannel): FileLock? =
        try {
            channel.tryLock()
        } catch (_: OverlappingFileLockException) {
            null
        }
}
