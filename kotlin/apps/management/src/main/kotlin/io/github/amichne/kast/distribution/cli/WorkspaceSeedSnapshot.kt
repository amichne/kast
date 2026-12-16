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
import kotlinx.serialization.EncodeDefault
import kotlinx.serialization.ExperimentalSerializationApi
import kotlinx.serialization.Required
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString

/**
 * One saved index per IDE distribution and Gradle home. Local captures save only the indexes of a stopped Host. Import
 * publishes into the same slot and can also provide a project model for the original checkout. Other workspaces still
 * receive only the indexes.
 */
internal class WorkspaceSeedSnapshots(
    store: ContainerStore,
    private val usableSpace: (Path) -> Long = { Files.getFileStore(it).usableSpace },
) {
    private val root: Path = store.root.resolve("shared/seeds")

    /** Refreshes the snapshot from a donor whose stop is already proven. A busy snapshot is left as it is. */
    fun capture(donor: AdmittedContainer, clone: (Path, Path) -> WorkspaceSeedClone): WorkspaceSeedSnapshotOutcome {
        if (donor.owned.dependencySharing != WorkspaceDependencySharing.SHARED)
            return WorkspaceSeedSnapshotOutcome.NotShared
        val key = snapshotKey(donor.runtime, donor.gradleHome)
        val captured = containerFiles {
            when (val exit = readContainerRecord<HostExitRecord>(HostExitRecord.path(donor.state))) {
                is Refinement.Rejected -> exit
                is Refinement.Refined ->
                    withSnapshotLock(key) {
                        // Reading the model parses every module file, so only a decision that needs it reads it.
                        val source =
                            SnapshotDonor(donor.id.text, exit.value.hostLifetime) {
                                IndexProjectLayout(donor.workspace)
                                    .libraryRoots(donor.state.resolve("system"), donor.gradleHome)
                            }
                        Refinement.Refined(replace(key, donor, source, clone))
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

    /** True when the complete snapshot holds the index that the donor's last Host saved. */
    fun holds(donor: AdmittedContainer): Boolean =
        when (val exit = containerFiles { readContainerRecord<HostExitRecord>(HostExitRecord.path(donor.state)) }) {
            is Refinement.Rejected -> false
            is Refinement.Refined -> {
                val snapshot = root.resolve(snapshotKey(donor.runtime, donor.gradleHome))
                val held = containerFiles { Refinement.Refined(readSnapshot(snapshot)) }
                held is Refinement.Refined &&
                    held.value?.donor == donor.id.text &&
                    held.value?.hostLifetime == exit.value.hostLifetime
            }
        }

    /** Seeds an unpublished workspace. Null means that no complete snapshot could be read. */
    fun seed(
        staged: StagedContainerCreation,
        clone: (Path, Path, WorkspaceSeedScope) -> WorkspaceSeedClone,
        projectOnly: Boolean = false,
    ): WorkspaceSeedResult? {
        val key = snapshotKey(staged.container.runtime, staged.creation.gradleHome)
        val seeded = containerFiles {
            withSnapshotLock(key) {
                val snapshot = root.resolve(key)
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
                Refinement.Refined(
                    transferSeed(system, target, scope, clone.scoped(scope)) {
                        record.received(staged.container, target, it)
                    }
                )
            }
        }
        return when (seeded) {
            is Refinement.Rejected -> null
            is Refinement.Refined -> seeded.value
        }
    }

    private fun WorkspaceSeedSnapshotRecord.received(
        container: AdmittedContainer,
        system: Path,
        transfer: WorkspaceSeedTransfer,
    ): WorkspaceSeedResult {
        if (donor == container.id.text && project == null) {
            val refreshed = containerFiles { Refinement.Refined(refreshLegacyIndex(container, system)) }
            if (refreshed !is Refinement.Refined || !refreshed.value)
                return WorkspaceSeedResult.CloneFailed(WorkspaceSeedCloneStage.REFRESH_RECORDS)
        }
        return WorkspaceSeedResult.SnapshotSeeded(donor, transfer)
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
                            SnapshotCapture.REPLACE -> copySnapshot(from, system, cloned.cause)
                        }
                }
            if (result == WorkspaceSeedSnapshotOutcome.Captured || result is WorkspaceSeedSnapshotOutcome.Copied)
                publish(key, staging, source.record())
            return result
        } finally {
            discard(staging)
        }
    }

    private fun copySnapshot(
        source: Path,
        system: Path,
        cause: WorkspaceSeedCloneUnsupported,
    ): WorkspaceSeedSnapshotOutcome {
        if (discardWorkspaceSeed(system) is Refinement.Rejected) return WorkspaceSeedSnapshotOutcome.CaptureFailed
        // Leave room for at least one recipient on this filesystem.
        val limit = minOf(MAXIMUM_COPY_BYTES, usableSpace(system) / 2)
        return when (val copy = copyWorkspaceSystem(source, system, WorkspaceSeedScope.INDEX, limit)) {
            is Refinement.Refined -> WorkspaceSeedSnapshotOutcome.Copied(cause)
            is Refinement.Rejected ->
                if (copy.failure == WorkspaceSeedCloneStage.COPY_LIMIT) WorkspaceSeedSnapshotOutcome.CopyLimit(cause)
                else WorkspaceSeedSnapshotOutcome.CaptureFailed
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
        private const val SNAPSHOT_RECORD = "seed.json"
        private const val MAXIMUM_COPY_BYTES = 1L shl 30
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

@OptIn(ExperimentalSerializationApi::class)
@Serializable
internal data class WorkspaceSeedSnapshotRecord(
    val donor: String,
    val hostLifetime: String,
    @EncodeDefault(EncodeDefault.Mode.NEVER) val project: IndexProject? = null,
    @Required val schemaVersion: Int = SCHEMA_VERSION,
    /** The donor model's Gradle cache JARs. Null when unknown, as for a record written before this field. */
    @EncodeDefault(EncodeDefault.Mode.NEVER) val libraries: LibraryRoots? = null,
) {
    companion object {
        const val SCHEMA_VERSION = 1
    }
}

/**
 * A stopped donor offered to the snapshot. [libraries] reads the donor's saved Gradle model at most once, and only when
 * the capture decision or the published record needs it.
 */
internal class SnapshotDonor(val donor: String, val hostLifetime: String, libraries: () -> LibraryRoots?) {
    val libraries: LibraryRoots? by lazy(LazyThreadSafetyMode.NONE, libraries)

    fun record(): WorkspaceSeedSnapshotRecord = WorkspaceSeedSnapshotRecord(donor, hostLifetime, libraries = libraries)
}

/** What a local capture may do with the saved snapshot of the same IDE distribution and Gradle home. */
internal enum class SnapshotCapture {
    /** Leave the saved snapshot in place. */
    KEEP,

    /** Replace it only by a clone. A byte copy would duplicate an index whose library JARs are unchanged. */
    CLONE,

    /** Replace it, by a byte copy where the filesystem refuses to clone. */
    REPLACE,
}

/**
 * A copy costs up to a gigabyte, so a filesystem without clones refreshes a saved index only when the donor's model
 * uses other Gradle cache JARs. Only an explicit import, or the model's own workspace after such a change, replaces a
 * prepared model. An unknown donor library set proves no change.
 */
internal fun snapshotCapture(saved: WorkspaceSeedSnapshotRecord?, source: SnapshotDonor): SnapshotCapture {
    if (saved == null) return SnapshotCapture.REPLACE
    if (saved.donor == source.donor && saved.hostLifetime == source.hostLifetime) return SnapshotCapture.KEEP
    // A prepared model with unknown JARs, or from another workspace, is kept without reading the donor's model.
    if (saved.project != null && (saved.libraries == null || saved.donor != source.donor)) return SnapshotCapture.KEEP
    val changed = source.libraries != null && source.libraries != saved.libraries
    return when {
        changed -> SnapshotCapture.REPLACE
        saved.project == null -> SnapshotCapture.CLONE
        else -> SnapshotCapture.KEEP
    }
}

@Serializable
private data class WorkspaceSeedSnapshotProgress(
    val result: WorkspaceSeedSnapshotOutcome,
    @Required val event: String = "kast_workspace_seed_snapshot",
)
