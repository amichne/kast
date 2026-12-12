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
 * Copies the seed storage byte for byte into an empty private destination, for a recipient whose filesystem cannot
 * clone. The source admission is the clone's own, so a copy reads nothing a clone would refuse.
 */
internal fun copyWorkspaceSystem(
    source: Path,
    destination: Path,
    scope: WorkspaceSeedScope,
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
