package io.github.amichne.kast.distribution.cli

import io.github.amichne.kast.kernel.Refinement
import java.nio.file.Files
import java.nio.file.LinkOption.NOFOLLOW_LINKS
import java.nio.file.Path
import kotlinx.serialization.Serializable

@Serializable internal data class FilesystemIdentity(val device: Long, val inode: Long, val owner: Long)

/** The reclamation receipt retains this binding until the workspace directory is gone. */
@Serializable
internal data class ManagedWorkspaceRemoval(
    val id: String,
    val identity: FilesystemIdentity,
    val recordSha256: String,
)

internal fun captureRetiredWorkspaceRemoval(
    store: ContainerStore,
    workspace: AdmittedWorkspace,
    observe: (UninstallCleanupObservation) -> Unit,
): ManagedWorkspaceRemoval {
    val generation = requireWorkspaceRemoval(store.admitGeneration(workspace))
    requireWorkspaceRemoval(admitContainerRetirement(generation))
    for (home in workspaceProfileHomes(workspace.directory)) cleanupUninstalledUserState(home, observe)
    return ManagedWorkspaceRemoval(
        workspace.id.text,
        filesystemIdentity(workspace.directory),
        sha256(workspace.directory.resolve("container.json")),
    )
}

internal fun workspaceProfileHomes(directory: Path): List<Path> {
    val homes = mutableListOf(directory.resolve("state/home"))
    val generations = directory.resolve("generations")
    if (Files.notExists(generations, NOFOLLOW_LINKS)) return homes
    val _ = requireWorkspaceRemoval(admitPrivateContainerDirectory(generations))
    Files.newDirectoryStream(generations).use { entries ->
        for (entry in entries) {
            if (
                homes.size >= MAXIMUM_PROFILE_GENERATIONS ||
                    !Regex("[a-f0-9]{8}-[a-f0-9]{4}-[a-f0-9]{4}-[a-f0-9]{4}-[a-f0-9]{12}")
                        .matches(entry.fileName.toString())
            )
                throw ManagementRejected("uninstall-workspaces", ContainerFailure.INVALID_RECORD.name)
            val _ = requireWorkspaceRemoval(admitPrivateContainerDirectory(entry))
            homes.add(entry.resolve("state/home"))
        }
    }
    return homes
}

internal fun removeWorkspaceProfile(directory: Path, proof: ManagedWorkspaceRemoval) {
    val _ = requireWorkspaceRemoval(ContainerId.parse(proof.id))
    if (!productDigest(proof.recordSha256))
        throw ManagementRejected("uninstall-workspaces", ContainerFailure.INVALID_RECORD.name)
    if (Files.notExists(directory, NOFOLLOW_LINKS)) return
    val _ = requireWorkspaceRemoval(admitPrivateContainerDirectory(directory))
    requireWorkspaceIdentity(directory, proof)
    val record = directory.resolve("container.json")
    val paths = remainingWorkspaceFiles(directory, proof)
    for (path in paths.filter { it != record && it != directory }.sortedDescending()) {
        requireWorkspaceIdentity(directory, proof)
        if (path.parent.toRealPath() != path.parent || filesystemIdentity(path).owner != proof.identity.owner)
            throw ManagementRejected("uninstall-workspaces", ContainerFailure.FOREIGN_STATE.name)
        Files.delete(path)
    }
    requireWorkspaceIdentity(directory, proof)
    Files.deleteIfExists(record)
    Files.delete(directory)
}

private fun remainingWorkspaceFiles(directory: Path, proof: ManagedWorkspaceRemoval): List<Path> {
    val record = directory.resolve("container.json")
    val paths = Files.walk(directory).use { it.limit(MAXIMUM_PROFILE_FILES + 1).toList() }
    return requireWorkspaceRemoval(
        when {
            paths.size > MAXIMUM_PROFILE_FILES -> Refinement.Rejected(ContainerFailure.CAPACITY_EXCEEDED)
            Files.notExists(record, NOFOLLOW_LINKS) && paths.size != 1 ->
                Refinement.Rejected(ContainerFailure.INVALID_RECORD)
            Files.exists(record, NOFOLLOW_LINKS) &&
                (!Files.isRegularFile(record, NOFOLLOW_LINKS) || sha256(record) != proof.recordSha256) ->
                Refinement.Rejected(ContainerFailure.INVALID_RECORD)
            paths.any { it.fileName.toString() == ".kast" } -> Refinement.Rejected(ContainerFailure.FOREIGN_STATE)
            else -> Refinement.Refined(paths)
        }
    )
}

private fun requireWorkspaceIdentity(directory: Path, proof: ManagedWorkspaceRemoval) {
    if (directory.toRealPath() != directory || filesystemIdentity(directory) != proof.identity)
        throw ManagementRejected("uninstall-workspaces", ContainerFailure.FOREIGN_STATE.name)
}

internal fun <T> requireWorkspaceRemoval(result: Refinement<T, ContainerFailure>): T =
    when (result) {
        is Refinement.Refined -> result.value
        is Refinement.Rejected -> throw ManagementRejected("uninstall-workspaces", result.failure.name)
    }

internal fun filesystemIdentity(path: Path): FilesystemIdentity =
    FilesystemIdentity(
        (Files.getAttribute(path, "unix:dev", NOFOLLOW_LINKS) as Number).toLong(),
        (Files.getAttribute(path, "unix:ino", NOFOLLOW_LINKS) as Number).toLong(),
        (Files.getAttribute(path, "unix:uid", NOFOLLOW_LINKS) as Number).toLong(),
    )

private const val MAXIMUM_PROFILE_GENERATIONS = 1024
internal const val MAXIMUM_PROFILE_FILES = 250_000L
