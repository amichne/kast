package io.github.amichne.kast.distribution.cli

import io.github.amichne.kast.kernel.Refinement
import java.io.IOException
import java.io.UncheckedIOException
import java.nio.file.Files
import java.nio.file.LinkOption.NOFOLLOW_LINKS
import java.nio.file.Path
import java.nio.file.StandardCopyOption
import java.nio.file.attribute.PosixFilePermissions

/** A recipient gets the full storage it requested. Only an extra snapshot has a copy budget. */
internal fun copyWorkspaceSystem(
    source: Path,
    destination: Path,
    scope: WorkspaceSeedScope,
): Refinement<Unit, WorkspaceSeedCloneStage> =
    copyAdmittedStorage(source, scope) { paths ->
        copyFiles(source, destination, paths)
        Refinement.Refined(Unit)
    }

private fun <T : Any> copyAdmittedStorage(
    source: Path,
    scope: WorkspaceSeedScope,
    copy: (List<Path>) -> Refinement<T, WorkspaceSeedCloneStage>,
): Refinement<T, WorkspaceSeedCloneStage> {
    var stage = WorkspaceSeedCloneStage.SOURCE_ADMISSION
    return try {
        if (admitPrivateContainerDirectory(source) is Refinement.Rejected) return Refinement.Rejected(stage)
        val paths =
            when (val selected = workspaceSeedFiles(source, scope)) {
                is Refinement.Rejected -> return Refinement.Rejected(stage)
                is Refinement.Refined -> selected.value
            }
        stage = WorkspaceSeedCloneStage.COPY
        copy(paths)
    } catch (_: IOException) {
        Refinement.Rejected(stage)
    } catch (_: UncheckedIOException) {
        Refinement.Rejected(stage)
    } catch (_: SecurityException) {
        Refinement.Rejected(stage)
    }
}

private fun copyFiles(source: Path, destination: Path, paths: List<Path>) {
    for (path in paths) {
        val target = destination.resolve(source.relativize(path))
        if (Files.isDirectory(path, NOFOLLOW_LINKS))
            Files.createDirectory(target, PosixFilePermissions.asFileAttribute(containerDirectoryMode))
        else Files.copy(path, target, NOFOLLOW_LINKS, StandardCopyOption.COPY_ATTRIBUTES)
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
    donor: AdmittedContainer,
    system: Path,
    cause: WorkspaceSeedCloneUnsupported,
    usableSpace: Long,
): WorkspaceSeedSnapshotOutcome {
    if (discardWorkspaceSeed(system) is Refinement.Rejected) return WorkspaceSeedSnapshotOutcome.CaptureFailed
    val limit = minOf(MAXIMUM_SNAPSHOT_COPY_BYTES, usableSpace / 2)
    val source = donor.state.resolve("system")
    val copy =
        copyAdmittedStorage(source, WorkspaceSeedScope.INDEX) { paths ->
            if (fitsCopyBudget(paths, limit)) {
                copyFiles(source, system, paths)
                Refinement.Refined(WorkspaceSeedSnapshotOutcome.Copied(cause))
            } else {
                val compact = paths.filterNot { source.relativize(it).toString().startsWith(VFS_CONTENT) }
                when {
                    !fitsCopyBudget(compact, limit) -> Refinement.Rejected(WorkspaceSeedCloneStage.COPY_LIMIT)
                    !copyDetachedIndex(donor, source, system, compact) ->
                        Refinement.Rejected(WorkspaceSeedCloneStage.REFRESH_RECORDS)
                    else -> Refinement.Refined(WorkspaceSeedSnapshotOutcome.Compacted(cause))
                }
            }
        }
    return when (copy) {
        is Refinement.Refined -> copy.value
        is Refinement.Rejected ->
            if (copy.failure == WorkspaceSeedCloneStage.COPY_LIMIT) WorkspaceSeedSnapshotOutcome.CopyLimit(cause)
            else WorkspaceSeedSnapshotOutcome.CaptureFailed
    }
}

/**
 * Apply the same detachment as an index export to a private copy of the file table. Move the repaired table out of
 * scratch before copying the rest, so the temporary name table and the snapshot never occupy extra space together.
 */
private fun copyDetachedIndex(donor: AdmittedContainer, source: Path, system: Path, paths: List<Path>): Boolean {
    val records = source.resolve(VFS_RECORDS)
    if (records !in paths) return false
    val detached = system.resolve(RECORDS_FILE)
    val ready =
        withDetachedRecords(donor, source, system) { copy ->
            Files.move(copy.resolve(RECORDS_FILE), detached)
            true
        }
    if (!ready || Files.size(detached) > Files.size(records)) return false
    copyFiles(source, system, paths.filterNot { it == records })
    Files.move(detached, system.resolve(VFS_RECORDS))
    return true
}

private const val MAXIMUM_SNAPSHOT_COPY_BYTES = 1L shl 30
