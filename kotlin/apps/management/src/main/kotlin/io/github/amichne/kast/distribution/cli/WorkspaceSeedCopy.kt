package io.github.amichne.kast.distribution.cli

import io.github.amichne.kast.kernel.Refinement
import java.io.IOException
import java.io.UncheckedIOException
import java.nio.file.Files
import java.nio.file.LinkOption.NOFOLLOW_LINKS
import java.nio.file.Path
import java.nio.file.StandardCopyOption
import java.nio.file.attribute.PosixFilePermissions

/**
 * Copies admitted storage into an empty private destination. A snapshot can limit its extra disk use before any file is
 * copied. A recipient still gets the full storage it requested.
 */
internal fun copyWorkspaceSystem(
    source: Path,
    destination: Path,
    scope: WorkspaceSeedScope,
    maximumBytes: Long? = null,
): Refinement<Unit, WorkspaceSeedCloneStage> {
    var stage = WorkspaceSeedCloneStage.SOURCE_ADMISSION
    return try {
        if (admitPrivateContainerDirectory(source) is Refinement.Rejected) return Refinement.Rejected(stage)
        val paths =
            when (val selected = workspaceSeedFiles(source, scope)) {
                is Refinement.Rejected -> return Refinement.Rejected(stage)
                is Refinement.Refined -> selected.value
            }
        stage = WorkspaceSeedCloneStage.COPY
        if (maximumBytes != null && !fitsCopyBudget(paths, maximumBytes))
            return Refinement.Rejected(WorkspaceSeedCloneStage.COPY_LIMIT)
        for (path in paths) {
            val target = destination.resolve(source.relativize(path))
            if (Files.isDirectory(path, NOFOLLOW_LINKS))
                Files.createDirectory(target, PosixFilePermissions.asFileAttribute(containerDirectoryMode))
            else Files.copy(path, target, NOFOLLOW_LINKS, StandardCopyOption.COPY_ATTRIBUTES)
        }
        Refinement.Refined(Unit)
    } catch (_: IOException) {
        Refinement.Rejected(stage)
    } catch (_: UncheckedIOException) {
        Refinement.Rejected(stage)
    } catch (_: SecurityException) {
        Refinement.Rejected(stage)
    }
}

private fun fitsCopyBudget(paths: List<Path>, maximumBytes: Long): Boolean {
    var remaining = maximumBytes
    for (path in paths) {
        if (Files.isDirectory(path, NOFOLLOW_LINKS)) continue
        val size = Files.size(path)
        if (size > remaining) return false
        remaining -= size
    }
    return true
}

/** Byte-copies a snapshot's index storage, within [MAXIMUM_SNAPSHOT_COPY_BYTES] and half of the [usableSpace]. */
internal fun copySnapshot(
    source: Path,
    system: Path,
    cause: WorkspaceSeedCloneUnsupported,
    usableSpace: Long,
): WorkspaceSeedSnapshotOutcome {
    if (discardWorkspaceSeed(system) is Refinement.Rejected) return WorkspaceSeedSnapshotOutcome.CaptureFailed
    // Leave room for at least one recipient on this filesystem.
    val limit = minOf(MAXIMUM_SNAPSHOT_COPY_BYTES, usableSpace / 2)
    return when (val copy = copyWorkspaceSystem(source, system, WorkspaceSeedScope.INDEX, limit)) {
        is Refinement.Refined -> WorkspaceSeedSnapshotOutcome.Copied(cause)
        is Refinement.Rejected ->
            if (copy.failure == WorkspaceSeedCloneStage.COPY_LIMIT) WorkspaceSeedSnapshotOutcome.CopyLimit(cause)
            else WorkspaceSeedSnapshotOutcome.CaptureFailed
    }
}

private const val MAXIMUM_SNAPSHOT_COPY_BYTES = 1L shl 30
