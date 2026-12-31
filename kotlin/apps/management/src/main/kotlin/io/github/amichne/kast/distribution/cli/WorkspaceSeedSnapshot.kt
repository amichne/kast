package io.github.amichne.kast.distribution.cli

import io.github.amichne.kast.distribution.contract.HostExitRecord
import io.github.amichne.kast.distribution.contract.configuration.WorkspaceDependencySharing
import io.github.amichne.kast.kernel.Refinement
import java.nio.channels.FileChannel
import java.nio.channels.OverlappingFileLockException
import java.nio.file.Files
import java.nio.file.LinkOption.NOFOLLOW_LINKS
import java.nio.file.Path
import java.nio.file.StandardCopyOption
import java.nio.file.StandardOpenOption
import java.nio.file.attribute.PosixFilePermissions
import java.util.UUID
import kotlinx.serialization.Required
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString

/**
 * Saved indexes per IDE distribution and Gradle home. A local capture saves the indexes of a stopped Host in the slot
 * of its Git repository. A checkout outside Git and an import use the shared slot. A prepared archive can supply its
 * Gradle model to the original checkout or another checkout with matching build inputs. Local captures also serve
 * siblings of the same repository. A seed takes the slot whose donor saves the recipient the most work. Other
 * workspaces receive only the indexes. [WorkspaceSeedSnapshotSlots] names, ranks, and limits the slots.
 */
internal class WorkspaceSeedSnapshots(
    store: ContainerStore,
    private val usableSpace: (Path) -> Long = { Files.getFileStore(it).usableSpace },
) {
    private val root: Path = store.root.resolve("shared/seeds")
    private val slots = WorkspaceSeedSnapshotSlots(root)

    /** Refreshes the snapshot from a donor whose stop is already proven. A busy snapshot is left as it is. */
    fun capture(donor: AdmittedContainer, clone: (Path, Path) -> WorkspaceSeedClone): WorkspaceSeedSnapshotOutcome {
        if (donor.owned.dependencySharing != WorkspaceDependencySharing.SHARED)
            return WorkspaceSeedSnapshotOutcome.NotShared
        val base = snapshotKey(donor.runtime, donor.gradleHome)
        val repository = gitCommonDirectory(donor.workspace)
        val key = repository?.let { WorkspaceSeedSnapshotSlots.repositorySlot(base, it) } ?: base
        val captured = containerFiles {
            when (val exit = readContainerRecord<HostExitRecord>(HostExitRecord.path(donor.state))) {
                is Refinement.Rejected -> exit
                is Refinement.Refined ->
                    withSnapshotLock(key) {
                        // Reading the model parses every module file, so only a decision that needs it reads it.
                        val source =
                            SnapshotDonor(
                                donor.id.text,
                                exit.value.hostLifetime,
                                repository,
                                buildInputDigest(donor.workspace),
                            ) {
                                IndexProjectLayout(donor.workspace)
                                    .libraryRoots(donor.state.resolve("system"), donor.gradleHome)
                            }
                        Refinement.Refined(replace(key, donor, source, clone)).also {
                            val published = Files.isDirectory(root.resolve(key), NOFOLLOW_LINKS)
                            if (published && key != base) retireSuperseded(base, key, source)
                        }
                    }
            }
        }
        val outcome =
            when (captured) {
                is Refinement.Rejected -> WorkspaceSeedSnapshotOutcome.CaptureFailed
                is Refinement.Refined -> captured.value ?: WorkspaceSeedSnapshotOutcome.Busy
            }
        System.err.println(containerJson.encodeToString(WorkspaceSeedSnapshotProgress(outcome)))
        return outcome
    }

    /** True when a complete snapshot slot holds the index that the donor's last Host saved. */
    fun holds(donor: AdmittedContainer): Boolean =
        when (val exit = containerFiles { readContainerRecord<HostExitRecord>(HostExitRecord.path(donor.state)) }) {
            is Refinement.Rejected -> false
            is Refinement.Refined -> {
                val held = containerFiles {
                    Refinement.Refined(
                        slots.of(snapshotKey(donor.runtime, donor.gradleHome)).any { slot ->
                            val record = readSnapshot(root.resolve(slot))
                            record?.donor == donor.id.text && record.hostLifetime == exit.value.hostLifetime
                        }
                    )
                }
                held is Refinement.Refined && held.value
            }
        }

    /** True when some slot of [base] holds a complete snapshot, so an import would replace it or stand beside it. */
    fun occupied(base: String): Boolean = slots.of(base).any { readSnapshot(root.resolve(it)) != null }

    /** True when the shared slot already holds the index that [source] describes. */
    fun holds(base: String, source: WorkspaceSeedSnapshotRecord): Boolean =
        readSnapshot(root.resolve(base))?.let { it.donor == source.donor && it.hostLifetime == source.hostLifetime } ==
            true

    /** Read the recipient's checkout once, before comparing both stopped workspaces and saved snapshots. */
    fun ranked(staged: StagedContainerCreation, recipient: WorkspaceSeedIdentity): List<RankedSnapshotSlot> {
        val ranked = containerFiles {
            Refinement.Refined(
                slots.ranked(
                    snapshotKey(staged.container.runtime, staged.creation.gradleHome),
                    staged.creation.id.text,
                    recipient,
                ) {
                    readSnapshot(root.resolve(it))
                }
            )
        }
        return when (ranked) {
            is Refinement.Rejected -> emptyList()
            is Refinement.Refined -> ranked.value
        }
    }

    /** The slot can be replaced between ranking and locking. Never transfer a different donor under the old rank. */
    fun seedFrom(
        slot: RankedSnapshotSlot,
        staged: StagedContainerCreation,
        requirement: SeedRequirement,
        clone: (Path, Path, WorkspaceSeedScope) -> WorkspaceSeedClone,
    ): WorkspaceSeedResult? {
        val seeded = containerFiles {
            withSnapshotLock(slot.key) {
                val snapshot = root.resolve(slot.key)
                val record = slot.record
                if (readSnapshot(snapshot) != record) return@withSnapshotLock Refinement.Refined(null)
                val system = snapshot.resolve("system")
                val contents = slot.contents(snapshot, staged)
                if (requirement == SeedRequirement.WITH_MODEL && contents == SeedContents.Index)
                    return@withSnapshotLock Refinement.Refined(null)
                val scope = contents.scope
                val target = ContainerProfileRoot.of(staged.staging).system
                Files.deleteIfExists(snapshot.resolve(WorkspaceSeedSnapshotSlots.USE_MARKER))
                Files.createFile(snapshot.resolve(WorkspaceSeedSnapshotSlots.USE_MARKER))
                val transfer =
                    transferSeed(system, target, scope, clone.scoped(scope)) {
                        record.received(staged.container, target, it, slot.affinity)
                    }
                Refinement.Refined(contents.completeSeed(staged, slot.affinity, transfer))
            }
        }
        return when (seeded) {
            is Refinement.Rejected -> null
            is Refinement.Refined -> seeded.value
        }
    }

    /**
     * Keeps at most [WorkspaceSeedSnapshotSlots.MAXIMUM_REPOSITORY_SLOTS] repository slots of [base], [kept] among
     * them, by removing the least recently used ones. Also removes a prepared model in the shared slot whose own donor
     * now uses other Gradle cache JARs, as a capture into the shared slot would replace it. A slot in use by a capture
     * or a seed stays; the next capture tries again.
     */
    private fun retireSuperseded(base: String, kept: String, source: SnapshotDonor) {
        for (slot in slots.evictable(base, kept) + base) {
            val _ = containerFiles {
                withSnapshotLock(slot) {
                    // An import can replace the shared model at any time, so only its record under the lock decides.
                    if (slot == base && !modelSuperseded(readSnapshot(root.resolve(base)), source))
                        return@withSnapshotLock Refinement.Refined(Unit)
                    discardLeftovers(slot)
                    val retired = root.resolve(".retired-$slot-${UUID.randomUUID()}")
                    Files.move(root.resolve(slot), retired, StandardCopyOption.ATOMIC_MOVE)
                    discard(retired)
                    Refinement.Refined(Unit)
                }
            }
        }
    }

    private fun WorkspaceSeedSnapshotRecord.received(
        container: AdmittedContainer,
        system: Path,
        transfer: WorkspaceSeedTransfer,
        affinity: WorkspaceSeedAffinity,
    ): WorkspaceSeedResult {
        if (donor == container.id.text && project == null) {
            val refreshed = containerFiles { Refinement.Refined(refreshLegacyIndex(container, system)) }
            if (refreshed !is Refinement.Refined || !refreshed.value)
                return WorkspaceSeedResult.CloneFailed(WorkspaceSeedCloneStage.REFRESH_RECORDS)
        }
        return WorkspaceSeedResult.SnapshotSeeded(donor, transfer, affinity)
    }

    private fun replace(
        key: String,
        donor: AdmittedContainer,
        source: SnapshotDonor,
        clone: (Path, Path) -> WorkspaceSeedClone,
    ): WorkspaceSeedSnapshotOutcome {
        val current = root.resolve(key)
        discardLeftovers(key)
        val saved = readSnapshot(current)
        val decision = snapshotCapture(saved, source)
        if (decision == SnapshotCapture.KEEP) return WorkspaceSeedSnapshotOutcome.Unchanged
        val staging = root.resolve(".staging-$key-${UUID.randomUUID()}")
        val from = donor.state.resolve("system")
        try {
            val system = Files.createDirectories(staging.resolve("system"), privateMode)
            val result =
                when (val cloned = clone(from, system)) {
                    WorkspaceSeedClone.Completed -> WorkspaceSeedSnapshotOutcome.Captured
                    is WorkspaceSeedClone.Failed -> WorkspaceSeedSnapshotOutcome.CaptureFailed
                    is WorkspaceSeedClone.Unsupported ->
                        when (decision) {
                            SnapshotCapture.KEEP,
                            SnapshotCapture.CLONE -> WorkspaceSeedSnapshotOutcome.Unchanged
                            SnapshotCapture.REPLACE -> copySnapshot(donor, system, cloned.cause, usableSpace(system))
                        }
                }
            if (
                result == WorkspaceSeedSnapshotOutcome.Captured ||
                    result is WorkspaceSeedSnapshotOutcome.Copied ||
                    result is WorkspaceSeedSnapshotOutcome.Compacted
            ) {
                val model = staging.resolve(SNAPSHOT_MODEL)
                val saved = SavedGradleModel(donor.workspace, from, donor.gradleHome)
                val withModel = saveSnapshotGradleModel(saved, model)
                if (!withModel) discard(model)
                publish(key, staging, if (withModel) source.recordWithModel(donor.workspace) else source.record())
            }
            return result
        } finally {
            discard(staging)
        }
    }

    /**
     * Installs a snapshot whose index storage [fill] writes into an empty private `system` directory, as an imported
     * index artifact does. A rejected fill leaves the current snapshot as it is.
     */
    fun <F> install(
        key: String,
        source: WorkspaceSeedSnapshotRecord,
        existing: ExistingSnapshot = ExistingSnapshot.REPLACE,
        libraries: (Path) -> LibraryRoots? = { null },
        fill: (Path) -> Refinement<Unit, F>,
    ): WorkspaceSeedSnapshotInstall<F> {
        val installed = containerFiles {
            withSnapshotLock(key) {
                if (existing == ExistingSnapshot.KEEP && readSnapshot(root.resolve(key)) != null)
                    return@withSnapshotLock Refinement.Refined(WorkspaceSeedSnapshotInstall.Occupied)
                discardLeftovers(key)
                val staging = root.resolve(".staging-$key-${UUID.randomUUID()}")
                val system = Files.createDirectories(staging.resolve("system"), privateMode)
                Refinement.Refined(
                    when (val filled = fill(system)) {
                        is Refinement.Rejected -> {
                            discard(staging)
                            WorkspaceSeedSnapshotInstall.FillRejected(filled.failure)
                        }
                        is Refinement.Refined -> {
                            publish(key, staging, source.copy(libraries = libraries(system)))
                            WorkspaceSeedSnapshotInstall.Installed
                        }
                    }
                )
            }
        }
        return when (installed) {
            is Refinement.Rejected -> WorkspaceSeedSnapshotInstall.StoreRejected(installed.failure)
            is Refinement.Refined -> installed.value ?: WorkspaceSeedSnapshotInstall.Busy
        }
    }

    private fun publish(key: String, staging: Path, source: WorkspaceSeedSnapshotRecord) {
        val current = root.resolve(key)
        // The record is written last, so a directory without one never held a complete snapshot.
        writeContainerRecord(staging.resolve(SNAPSHOT_RECORD), source)
        // Each rename is atomic: a reader sees the old complete snapshot, the new one, or none.
        val retired = root.resolve(".retired-$key-${UUID.randomUUID()}")
        if (Files.exists(current, NOFOLLOW_LINKS)) Files.move(current, retired, StandardCopyOption.ATOMIC_MOVE)
        Files.move(staging, current, StandardCopyOption.ATOMIC_MOVE)
        discard(retired)
    }

    private fun readSnapshot(snapshot: Path): WorkspaceSeedSnapshotRecord? {
        if (Files.notExists(snapshot, NOFOLLOW_LINKS)) return null
        if (admitPrivateContainerDirectory(snapshot) is Refinement.Rejected) return null
        val system = snapshot.resolve("system")
        if (admitPrivateContainerDirectory(system) is Refinement.Rejected) return null
        if (!WORKSPACE_SEED_STORAGE.all { Files.isDirectory(system.resolve(it), NOFOLLOW_LINKS) }) return null
        return when (val record = readContainerRecord<WorkspaceSeedSnapshotRecord>(snapshot.resolve(SNAPSHOT_RECORD))) {
            is Refinement.Rejected -> null
            is Refinement.Refined ->
                record.value.takeIf {
                    it.schemaVersion == WorkspaceSeedSnapshotRecord.SCHEMA_VERSION &&
                        ContainerId.parse(it.donor) is Refinement.Refined
                }
        }
    }

    /** An interrupted capture's leftovers are never read; the next capture under the same lock removes them. */
    private fun discardLeftovers(key: String) {
        Files.newDirectoryStream(root).use { entries ->
            for (entry in entries.toList()) {
                val name = entry.fileName.toString()
                if (name.startsWith(".staging-$key-") || name.startsWith(".retired-$key-")) discard(entry)
            }
        }
    }

    private fun discard(directory: Path) {
        if (Files.notExists(directory, NOFOLLOW_LINKS)) return
        Files.walk(directory).use { paths ->
            for (path in paths.sorted(Comparator.reverseOrder()).toList()) Files.delete(path)
        }
    }

    /** Nonblocking: capture and seeding never wait for each other. A contended lock yields null. */
    private fun <T : Any> withSnapshotLock(
        key: String,
        action: () -> Refinement<T?, ContainerFailure>,
    ): Refinement<T?, ContainerFailure> {
        when (val owned = privateContainerDirectory(root)) {
            is Refinement.Rejected -> return owned
            is Refinement.Refined -> Unit
        }
        FileChannel.open(root.resolve("$key.lock"), StandardOpenOption.CREATE, StandardOpenOption.WRITE).use { channel
            ->
            val lock =
                try {
                    channel.tryLock()
                } catch (_: OverlappingFileLockException) {
                    null
                } ?: return Refinement.Refined(null)
            return lock.use { action() }
        }
    }

    companion object {
        private const val SNAPSHOT_RECORD = WorkspaceSeedSnapshotSlots.SNAPSHOT_RECORD
        const val SNAPSHOT_MODEL = "model"
        private val privateMode = PosixFilePermissions.asFileAttribute(containerDirectoryMode)

        /** Index storage is valid for one IDE distribution; the Gradle home decides how much a recipient reuses. */
        fun snapshotKey(runtime: AdmittedContainerRuntime, gradleHome: Path): String =
            snapshotKey(IndexStorage.of(runtime), gradleHome)

        fun snapshotKey(storage: IndexStorage, gradleHome: Path): String =
            sha256Text(
                listOf(
                        storage.platform.publicName,
                        storage.platformBuild,
                        storage.distributionSha256,
                        gradleHome.toString(),
                    )
                    .joinToString("\n")
            )
    }
}

@Serializable
internal sealed interface WorkspaceSeedSnapshotOutcome {
    @Serializable @SerialName("CAPTURED") data object Captured : WorkspaceSeedSnapshotOutcome

    @Serializable @SerialName("UNCHANGED") data object Unchanged : WorkspaceSeedSnapshotOutcome

    @Serializable @SerialName("BUSY") data object Busy : WorkspaceSeedSnapshotOutcome

    @Serializable @SerialName("NOT_SHARED") data object NotShared : WorkspaceSeedSnapshotOutcome

    @Serializable
    @SerialName("COPIED")
    data class Copied(val cause: WorkspaceSeedCloneUnsupported) : WorkspaceSeedSnapshotOutcome

    /** A copy without cached file contents, after the Host's storage tool cleared their references. */
    @Serializable
    @SerialName("COMPACTED")
    data class Compacted(val cause: WorkspaceSeedCloneUnsupported) : WorkspaceSeedSnapshotOutcome

    @Serializable
    @SerialName("COPY_LIMIT")
    data class CopyLimit(val cause: WorkspaceSeedCloneUnsupported) : WorkspaceSeedSnapshotOutcome

    @Serializable @SerialName("CAPTURE_FAILED") data object CaptureFailed : WorkspaceSeedSnapshotOutcome
}

/** What an import does with a snapshot that this machine already has. */
internal enum class ExistingSnapshot {
    REPLACE,
    KEEP,
}

internal sealed interface WorkspaceSeedSnapshotInstall<out F> {
    data object Installed : WorkspaceSeedSnapshotInstall<Nothing>

    /** A capture or a seed holds the snapshot; nothing was written. */
    data object Busy : WorkspaceSeedSnapshotInstall<Nothing>

    /** A snapshot that [ExistingSnapshot.KEEP] protects; nothing was written. */
    data object Occupied : WorkspaceSeedSnapshotInstall<Nothing>

    data class FillRejected<F>(val failure: F) : WorkspaceSeedSnapshotInstall<F>

    data class StoreRejected(val failure: ContainerFailure) : WorkspaceSeedSnapshotInstall<Nothing>
}

@Serializable
private data class WorkspaceSeedSnapshotProgress(
    val result: WorkspaceSeedSnapshotOutcome,
    @Required val event: String = "kast_workspace_seed_snapshot",
)
