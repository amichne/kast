package io.github.amichne.kast.distribution.cli

import io.github.amichne.kast.kernel.Refinement
import java.nio.file.Files
import java.nio.file.LinkOption.NOFOLLOW_LINKS
import java.nio.file.Path
import java.nio.file.StandardCopyOption

/**
 * After a runtime change, a workspace keeps one index storage: the storage of [current]. A retired generation goes
 * completely, unless its IDE lock or its change evidence is unsettled. Then it loses only what the Host can build
 * again. The caller holds the preparation lock and has published [current].
 *
 * A rejection is reported and does not change the published generation. The next runtime change tries again.
 */
internal fun reclaimRetiredGenerations(current: AdmittedContainer) {
    val generations = current.directory.resolve("generations")
    reportReclamation(
        reclamationFiles {
            // An interrupted rebuild or reclamation left these. Nothing can select them.
            val abandoned = children(generations, ".creating-*") + children(current.directory, "$DETACHED*")
            abandoned.map { discardRetired(current.directory, it) }.firstOrNull { it is Refinement.Rejected }
                ?: Refinement.Refined(Unit)
        }
    )
    reportReclamation(reclamationFiles { reclaimStorage(current.directory, current.directory) })
    for (profile in children(generations, "*").filter { it != current.profile }) {
        reportReclamation(reclamationFiles { reclaimGeneration(current.directory, profile) })
    }
}

/** The first generation lives in the workspace directory, whose private Gradle home later generations use. */
private fun reclaimStorage(workspace: Path, profile: Path): Refinement<Unit, ContainerFailure> =
    when (val settled = admitRemovalProfile(ContainerProfileRoot.of(profile).home)) {
        is Refinement.Rejected -> settled
        is Refinement.Refined -> discardRetired(workspace, ContainerProfileRoot.of(profile).system)
    }

private fun reclaimGeneration(workspace: Path, profile: Path): Refinement<Unit, ContainerFailure> {
    when (val private = admitPrivateContainerDirectory(profile)) {
        is Refinement.Rejected -> return private
        is Refinement.Refined -> Unit
    }
    when (val storage = reclaimStorage(workspace, profile)) {
        is Refinement.Rejected -> return storage
        is Refinement.Refined -> Unit
    }
    cleanupUninstalledUserState(ContainerProfileRoot.of(profile).home) {}
    // An uninstall reads every generation. A partly deleted one must not be among them.
    val detached = workspace.resolve("$DETACHED${profile.fileName}")
    Files.move(profile, detached, StandardCopyOption.ATOMIC_MOVE)
    return discardRetired(workspace, detached)
}

/** Deletes a tree only when it is bounded and completely owned by the owner of [workspace]. */
private fun discardRetired(workspace: Path, tree: Path): Refinement<Unit, ContainerFailure> {
    if (Files.notExists(tree, NOFOLLOW_LINKS)) return Refinement.Refined(Unit)
    val owner = Files.getOwner(workspace, NOFOLLOW_LINKS)
    val paths = Files.walk(tree).use { it.limit(MAXIMUM_PROFILE_FILES + 1).toList() }
    if (paths.size > MAXIMUM_PROFILE_FILES) return Refinement.Rejected(ContainerFailure.CAPACITY_EXCEEDED)
    if (paths.any { Files.getOwner(it, NOFOLLOW_LINKS) != owner })
        return Refinement.Rejected(ContainerFailure.FOREIGN_STATE)
    for (path in paths.asReversed()) Files.delete(path)
    return Refinement.Refined(Unit)
}

private fun children(directory: Path, pattern: String): List<Path> =
    Files.newDirectoryStream(directory, pattern).use { it.toList() }

private const val DETACHED = ".retired-"
