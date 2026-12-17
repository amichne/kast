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
 * of its Git repository; a checkout outside Git, and an import, use the shared slot. Import can also provide a project
 * model for the original checkout. A local capture also saves the donor's Gradle model, which a sibling of the same
 * repository receives to move to its own root. A seed takes the slot whose donor saves the recipient the most work.
 * Other workspaces receive only the indexes. [WorkspaceSeedSnapshotSlots] names, ranks, and limits the slots.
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

    /**
     * Seeds an unpublished workspace from the slot that saves it the most work: the slot that holds a prepared model
     * for this exact checkout, then the slots ranked by [WorkspaceSeedAffinity] and the most recent use. Null means
     * that no complete snapshot could be read. With [projectOnly], only a slot with this checkout's model can seed it.
     */
    fun seed(
        staged: StagedContainerCreation,
        clone: (Path, Path, WorkspaceSeedScope) -> WorkspaceSeedClone,
        projectOnly: Boolean = false,
    ): WorkspaceSeedResult? {
        val ranked = containerFiles {
            Refinement.Refined(
                slots.ranked(
                    snapshotKey(staged.container.runtime, staged.creation.gradleHome),
                    staged.creation.id.text,
                    WorkspaceSeedIdentity.of(staged.creation.workspace),
                ) {
                    readSnapshot(root.resolve(it))
                }
            )
        }
        val candidates =
            when (ranked) {
                is Refinement.Rejected -> return null
                is Refinement.Refined -> ranked.value
            }
        return listOf(true, projectOnly).distinct().firstNotNullOfOrNull { only ->
            candidates.firstNotNullOfOrNull { seedFrom(it, staged, clone, only) }
        }
    }

    private fun seedFrom(
        slot: RankedSnapshotSlot,
        staged: StagedContainerCreation,
        clone: (Path, Path, WorkspaceSeedScope) -> WorkspaceSeedClone,
        projectOnly: Boolean,
    ): WorkspaceSeedResult? {
        val seeded = containerFiles {
            withSnapshotLock(slot.key) {
                val snapshot = root.resolve(slot.key)
                val record = readSnapshot(snapshot) ?: return@withSnapshotLock Refinement.Refined(null)
                // The donor id is the digest of the canonical workspace path, never the display name.
                val system = snapshot.resolve("system")
                val workspace = staged.creation.workspace
                val scope =
                    if (
                        record.donor == staged.creation.id.text &&
                            record.project?.root == workspace.toString() &&
                            IndexProjectLayout(workspace).canSeed(system, record.project, staged.creation.gradleHome)
                    )
                        WorkspaceSeedScope.WORKSPACE
                    else WorkspaceSeedScope.INDEX
                if (projectOnly && scope != WorkspaceSeedScope.WORKSPACE)
                    return@withSnapshotLock Refinement.Refined(null)
                val target = staged.staging.resolve("state/system")
                Files.deleteIfExists(snapshot.resolve(WorkspaceSeedSnapshotSlots.USE_MARKER))
                Files.createFile(snapshot.resolve(WorkspaceSeedSnapshotSlots.USE_MARKER))
                Refinement.Refined(
                    transferSeed(system, target, scope, clone.scoped(scope)) {
                            record.received(staged.container, target, it, slot.affinity)
                        }
                        .also { seedSnapshotGradleModel(record, snapshot, slot.affinity, it, staged, target) }
                )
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
            containerFiles {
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
                            SnapshotCapture.REPLACE -> copySnapshot(from, system, cloned.cause, usableSpace(system))
                        }
                }
            if (result == WorkspaceSeedSnapshotOutcome.Captured || result is WorkspaceSeedSnapshotOutcome.Copied) {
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
        libraries: (Path) -> LibraryRoots? = { null },
        fill: (Path) -> Refinement<Unit, F>,
    ): WorkspaceSeedSnapshotInstall<F> {
        val installed = containerFiles {
            withSnapshotLock(key) {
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

    @Serializable
    @SerialName("COPY_LIMIT")
    data class CopyLimit(val cause: WorkspaceSeedCloneUnsupported) : WorkspaceSeedSnapshotOutcome

    @Serializable @SerialName("CAPTURE_FAILED") data object CaptureFailed : WorkspaceSeedSnapshotOutcome
}

internal sealed interface WorkspaceSeedSnapshotInstall<out F> {
    data object Installed : WorkspaceSeedSnapshotInstall<Nothing>

    /** A capture or a seed holds the snapshot; nothing was written. */
    data object Busy : WorkspaceSeedSnapshotInstall<Nothing>

    data class FillRejected<F>(val failure: F) : WorkspaceSeedSnapshotInstall<F>

    data class StoreRejected(val failure: ContainerFailure) : WorkspaceSeedSnapshotInstall<Nothing>
}

@Serializable
private data class WorkspaceSeedSnapshotProgress(
    val result: WorkspaceSeedSnapshotOutcome,
    @Required val event: String = "kast_workspace_seed_snapshot",
)
