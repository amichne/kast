package io.github.amichne.kast.distribution.cli

import io.github.amichne.kast.kernel.Refinement
import java.nio.file.FileSystem
import java.nio.file.Path
import kotlinx.serialization.EncodeDefault
import kotlinx.serialization.ExperimentalSerializationApi
import kotlinx.serialization.Required
import kotlinx.serialization.Serializable

/** What a snapshot slot saved from its donor. */
@OptIn(ExperimentalSerializationApi::class)
@Serializable
internal data class WorkspaceSeedSnapshotRecord(
    val donor: String,
    val hostLifetime: String,
    @EncodeDefault(EncodeDefault.Mode.NEVER) val project: IndexProject? = null,
    @Required val schemaVersion: Int = SCHEMA_VERSION,
    /** The donor model's Gradle cache JARs. Null when unknown, as for a record written before this field. */
    @EncodeDefault(EncodeDefault.Mode.NEVER) val libraries: LibraryRoots? = null,
    /** The donor's Git common directory. Null when unknown, as for an import or a checkout outside Git. */
    @EncodeDefault(EncodeDefault.Mode.NEVER) val repository: String? = null,
    /** The digest of the donor's Gradle build files. Null when unknown. */
    @EncodeDefault(EncodeDefault.Mode.NEVER) val buildInputs: String? = null,
    /** The donor's workspace root, when the slot also saved its Gradle model under `model`. */
    @EncodeDefault(EncodeDefault.Mode.NEVER) val modelRoot: String? = null,
    /** An import wrote the slot. Its donor can have the same checkout path as a workspace of this machine. */
    @EncodeDefault(EncodeDefault.Mode.NEVER) val imported: Boolean = false,
) {
    /** What the donor shares with a recipient, for ranking. */
    fun identity(fileSystem: FileSystem): WorkspaceSeedIdentity =
        WorkspaceSeedIdentity(
            repository?.let { GitCommonDirectory(fileSystem.getPath(it)) },
            buildInputs?.let(::BuildInputDigest),
        )

    companion object {
        const val SCHEMA_VERSION = 1
    }
}

/**
 * A stopped donor offered to the snapshot. [libraries] reads the donor's saved Gradle model at most once, and only when
 * the capture decision or the published record needs it. [buildInputs] lists each directory of the donor's checkout, so
 * only a published record reads it: a Host start waits for a capture that keeps the saved snapshot.
 */
internal class SnapshotDonor(
    val donor: String,
    val hostLifetime: String,
    private val repository: GitCommonDirectory? = null,
    private val buildInputs: () -> BuildInputDigest? = { null },
    libraries: () -> LibraryRoots?,
) {
    val libraries: LibraryRoots? by lazy(LazyThreadSafetyMode.NONE, libraries)

    fun record(): WorkspaceSeedSnapshotRecord =
        WorkspaceSeedSnapshotRecord(
            donor,
            hostLifetime,
            libraries = libraries,
            repository = repository?.path?.toString(),
            buildInputs = buildInputs()?.hex,
        )

    /** The record of a capture that also saved the model of the donor at [workspace]. */
    fun recordWithModel(workspace: Path): WorkspaceSeedSnapshotRecord = record().copy(modelRoot = workspace.toString())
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

/**
 * True when [saved] holds a prepared model of [source]'s own workspace and that workspace now uses other Gradle cache
 * JARs. A capture into another slot then retires the model, as a capture into its slot would replace it.
 */
internal fun modelSuperseded(saved: WorkspaceSeedSnapshotRecord?, source: SnapshotDonor): Boolean =
    saved?.project != null && saved.donor == source.donor && snapshotCapture(saved, source) == SnapshotCapture.REPLACE

internal fun WorkspaceSeedSnapshotRecord.received(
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
