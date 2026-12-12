package io.github.amichne.kast.distribution.cli

import io.github.amichne.kast.distribution.contract.InstallationFilesystemIdentity
import io.github.amichne.kast.distribution.contract.ManagementRoot
import io.github.amichne.kast.distribution.managed.removalProcessUid
import io.github.amichne.kast.kernel.Refinement
import java.nio.file.Files
import java.nio.file.LinkOption.NOFOLLOW_LINKS
import java.nio.file.Path
import kotlinx.serialization.Serializable

/** The existing uninstall journal retains this binding until every selected profile is gone. */
@Serializable
internal data class ManagedWorkspaceRemoval(
    val id: String,
    val identity: InstallationFilesystemIdentity,
    val recordSha256: String,
)

internal fun uninstallWorkspaceStore(root: Path): ContainerStore =
    requireWorkspaceRemoval(containerStore(ManagementRoot.of(root).share.workspaceStore))

internal fun prepareProductWorkspaceRemoval(
    root: Path,
    home: Path,
    environment: Map<String, String>,
    observe: (UninstallCleanupObservation) -> Unit,
    persist: (List<ManagedWorkspaceRemoval>) -> Unit,
): List<ManagedWorkspaceRemoval> {
    if (Files.exists(uninstallJournalPath(root), NOFOLLOW_LINKS)) return readUninstallRetirement(root).workspaceRemovals
    val store = uninstallWorkspaceStore(root)
    val selectedEnvironment = environment + mapOf("KAST_INSTALL_ROOT" to root.toString(), "HOME" to home.toString())
    val lifecycle =
        requireWorkspaceRemoval(
            InstallationLifecycle.admitProduct(root, home, selectedEnvironment, store.platform, LifecycleExecution())
        )
    val session = OwnedChildSession()
    return lifecycle.duringUninstallPreparation {
        // The exterior store-removal lease excludes new admission. Prove rejected entries
        // inactive before fencing or retiring any admitted neighbor.
        for (entry in requireWorkspaceRemoval(store.enumerate())) {
            if (entry is ContainerStoreEntry.Rejected) captureRejectedWorkspaceRemoval(store, entry, observe)
        }
        requireWorkspaceRemoval(
            retireSelectedWorkspaces(
                store,
                {
                    when (val entries = store.enumerate()) {
                        is Refinement.Rejected -> entries
                        is Refinement.Refined ->
                            Refinement.Refined(entries.value.filterIsInstance<ContainerStoreEntry.Admitted>())
                    }
                },
                lifecycle::fenceManagedProduct,
            ) {
                shutdownContainerHost(it, selectedEnvironment, session)
            }
        )
        requireWorkspaceRemoval(lifecycle.retireManagedCoordinator())
        val removals = captureWorkspaceRemovals(store, observe)
        persist(removals)
        removals
    }
}

/** Immutable payload removal has already emptied runtimes; only known empty locks remain here. */
internal fun cleanupRemovedWorkspaceStore(root: Path) {
    val store = uninstallWorkspaceStore(root)
    if (Files.notExists(store.root, NOFOLLOW_LINKS)) return
    requireWorkspaceRemoval(admitPrivateContainerDirectory(store.root))
    Files.newDirectoryStream(store.root).use { entries ->
        if (entries.any { it.fileName.toString() !in setOf("locks", "container.lock", "runtimes", "shared") })
            throw ManagementRejected("uninstall-workspaces", ContainerFailure.FOREIGN_STATE.name)
    }
    removeSharedWorkspaceGradle(store)
    removeWorkspaceQueryLocks(store.root.resolve("locks"))
    if (Files.exists(store.runtimes, NOFOLLOW_LINKS)) {
        requireWorkspaceRemoval(admitPrivateContainerDirectory(store.runtimes))
        Files.delete(store.runtimes)
    }
    removeWorkspaceLock(store.root.resolve("container.lock"))
    Files.delete(store.root)
}

/** Only the fixed Kast-owned cache, index snapshots and JDKs are in this deletion scope; links grant no authority. */
private fun removeSharedWorkspaceGradle(store: ContainerStore) {
    val shared = store.root.resolve("shared")
    if (Files.notExists(shared, NOFOLLOW_LINKS)) return
    requireWorkspaceRemoval(admitPrivateContainerDirectory(shared))
    val owned = listOf(store.sharedGradleHome, shared.resolve("seeds"), shared.resolve("jdks"))
    Files.newDirectoryStream(shared).use { entries ->
        if (entries.any { it !in owned })
            throw ManagementRejected("uninstall-workspaces", ContainerFailure.FOREIGN_STATE.name)
    }
    val owner = Files.getOwner(shared, NOFOLLOW_LINKS)
    for (directory in owned) if (Files.exists(directory, NOFOLLOW_LINKS)) removeSharedDirectory(directory, owner)
    Files.delete(shared)
}

private fun removeSharedDirectory(directory: Path, owner: java.nio.file.attribute.UserPrincipal) {
    requireWorkspaceRemoval(admitPrivateContainerDirectory(directory))
    val paths = Files.walk(directory).use { it.limit(MAXIMUM_SHARED_GRADLE_FILES + 1).toList() }
    if (
        paths.size > MAXIMUM_SHARED_GRADLE_FILES ||
            paths.any { Files.getOwner(it, NOFOLLOW_LINKS) != owner || it.fileName.toString() == ".kast" }
    )
        throw ManagementRejected("uninstall-workspaces", ContainerFailure.FOREIGN_STATE.name)
    for (path in paths.sortedDescending()) {
        requireWorkspaceRemoval(
            if (path.parent.toRealPath() == path.parent) Refinement.Refined(Unit)
            else Refinement.Rejected(ContainerFailure.FOREIGN_STATE)
        )
        Files.delete(path)
    }
}

private const val MAXIMUM_SHARED_GRADLE_FILES = 2_000_000L

private fun removeWorkspaceQueryLocks(locks: Path) {
    if (Files.notExists(locks, NOFOLLOW_LINKS)) return
    requireWorkspaceRemoval(admitPrivateContainerDirectory(locks))
    Files.newDirectoryStream(locks).use { entries ->
        for (path in entries) {
            val name = path.fileName.toString()
            if (!name.endsWith(".queries.lock"))
                throw ManagementRejected("uninstall-workspaces", ContainerFailure.FOREIGN_STATE.name)
            requireWorkspaceRemoval(ContainerId.parse(name.removeSuffix(".queries.lock")))
            removeWorkspaceLock(path)
        }
    }
    Files.delete(locks)
}

private fun removeWorkspaceLock(path: Path) {
    if (Files.notExists(path, NOFOLLOW_LINKS)) return
    if (
        !Files.isRegularFile(path, NOFOLLOW_LINKS) ||
            Files.size(path) != 0L ||
            uninstallFilesystemIdentity(path).owner != removalProcessUid
    )
        throw ManagementRejected("uninstall-workspaces", ContainerFailure.FOREIGN_STATE.name)
    Files.delete(path)
}

/** Called behind the product fence and exterior store-removal lease, after all Hosts retired. */
internal fun captureWorkspaceRemovals(
    store: ContainerStore,
    observe: (UninstallCleanupObservation) -> Unit,
): List<ManagedWorkspaceRemoval> {
    val entries = requireWorkspaceRemoval(store.enumerate())
    val removals = mutableListOf<ManagedWorkspaceRemoval>()
    for (entry in entries) {
        removals +=
            when (entry) {
                is ContainerStoreEntry.Admitted -> captureRetiredWorkspaceRemoval(store, entry.workspace, observe)
                is ContainerStoreEntry.Rejected -> captureRejectedWorkspaceRemoval(store, entry, observe)
            }
    }
    return removals
}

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
        uninstallFilesystemIdentity(workspace.directory),
        sha256(workspace.directory.resolve("container.json")),
    )
}

internal fun workspaceProfileHomes(directory: Path): List<Path> {
    val homes = mutableListOf(directory.resolve("state/home"))
    val generations = directory.resolve("generations")
    if (Files.notExists(generations, NOFOLLOW_LINKS)) return homes
    requireWorkspaceRemoval(admitPrivateContainerDirectory(generations))
    Files.newDirectoryStream(generations).use { entries ->
        for (entry in entries) {
            if (
                homes.size >= MAXIMUM_PROFILE_GENERATIONS ||
                    !Regex("[a-f0-9]{8}-[a-f0-9]{4}-[a-f0-9]{4}-[a-f0-9]{4}-[a-f0-9]{12}")
                        .matches(entry.fileName.toString())
            )
                throw ManagementRejected("uninstall-workspaces", ContainerFailure.INVALID_RECORD.name)
            requireWorkspaceRemoval(admitPrivateContainerDirectory(entry))
            homes.add(entry.resolve("state/home"))
        }
    }
    return homes
}

/** Keeps the ownership record until last, so interrupted erasure can still check its exact bytes. */
internal fun removeWorkspaceProfiles(store: ContainerStore, proofs: List<ManagedWorkspaceRemoval>) {
    if (proofs.size > MAXIMUM_CONTAINER_ENTRIES || proofs.map { it.id }.distinct().size != proofs.size)
        throw ManagementRejected("uninstall-workspaces", ContainerFailure.INVALID_RECORD.name)
    if (Files.notExists(store.containers, NOFOLLOW_LINKS)) return
    requireWorkspaceRemoval(admitPrivateContainerDirectory(store.containers))
    val expected = proofs.map { it.id }.toSet()
    Files.newDirectoryStream(store.containers).use { entries ->
        if (entries.any { it.fileName.toString() !in expected && !containerFinderMetadata(it) })
            throw ManagementRejected("uninstall-workspaces", ContainerFailure.FOREIGN_STATE.name)
    }
    for (proof in proofs) {
        val id = requireWorkspaceRemoval(ContainerId.parse(proof.id))
        requireWorkspaceRemoval(
            ContainerQueryLease.whileReclaiming(store, id) {
                val directory = store.containers.resolve(proof.id)
                if (Files.notExists(directory, NOFOLLOW_LINKS)) Refinement.Refined(Unit)
                else withWorkspaceRemovalLock(directory) { removeWorkspaceProfile(directory, proof) }
            }
        )
    }
    val metadata = store.containers.resolve(".DS_Store")
    if (containerFinderMetadata(metadata)) Files.delete(metadata)
    Files.delete(store.containers)
}

internal fun removeWorkspaceProfile(directory: Path, proof: ManagedWorkspaceRemoval) {
    requireWorkspaceRemoval(ContainerId.parse(proof.id))
    if (!productDigest(proof.recordSha256))
        throw ManagementRejected("uninstall-workspaces", ContainerFailure.INVALID_RECORD.name)
    if (Files.notExists(directory, NOFOLLOW_LINKS)) return
    requireWorkspaceRemoval(admitPrivateContainerDirectory(directory))
    requireWorkspaceIdentity(directory, proof)
    val record = directory.resolve("container.json")
    val paths = remainingWorkspaceFiles(directory, proof)
    for (path in paths.filter { it != record && it != directory }.sortedDescending()) {
        requireWorkspaceIdentity(directory, proof)
        if (path.parent.toRealPath() != path.parent || uninstallFilesystemIdentity(path).owner != proof.identity.owner)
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
    if (directory.toRealPath() != directory || uninstallFilesystemIdentity(directory) != proof.identity)
        throw ManagementRejected("uninstall-workspaces", ContainerFailure.FOREIGN_STATE.name)
}

internal fun <T> requireWorkspaceRemoval(result: Refinement<T, ContainerFailure>): T =
    when (result) {
        is Refinement.Refined -> result.value
        is Refinement.Rejected -> throw ManagementRejected("uninstall-workspaces", result.failure.name)
    }

private const val MAXIMUM_PROFILE_GENERATIONS = 1024
internal const val MAXIMUM_PROFILE_FILES = 250_000L
