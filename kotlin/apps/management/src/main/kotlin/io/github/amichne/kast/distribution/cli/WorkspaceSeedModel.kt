package io.github.amichne.kast.distribution.cli

import io.github.amichne.kast.distribution.contract.gradle.GradleModelRelocationRecord
import java.io.IOException
import java.nio.file.Files
import java.nio.file.LinkOption.NOFOLLOW_LINKS
import java.nio.file.Path
import java.nio.file.StandardOpenOption.CREATE_NEW
import java.nio.file.StandardOpenOption.WRITE
import java.nio.file.attribute.PosixFilePermissions
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString

/** Whether a new workspace received a sibling's imported Gradle model to move to its own root. */
@Serializable
internal enum class WorkspaceSeedModel {
    /** The model files and a relocation record wait for the first Host, which decides whether the model is current. */
    @SerialName("RELOCATABLE") RELOCATABLE,

    /** The donor saved no complete model, or the model names a Gradle cache JAR that is gone. */
    @SerialName("NO_COMPLETE_MODEL") NO_COMPLETE_MODEL,

    /** A file could not be written; every file written was removed, so the Host imports as for a new workspace. */
    @SerialName("COPY_FAILED") COPY_FAILED,
}

/** Where a donor's project file goes in a sibling workspace's layout. */
internal sealed interface ProjectFilePlacement {
    data class Moved(val name: String) : ProjectFilePlacement

    /** Valid only at the donor's root. */
    data object RootBound : ProjectFilePlacement

    /** Not one of the layout's project files. */
    data object Foreign : ProjectFilePlacement
}

@Serializable
private data class WorkspaceSeedModelProgress(
    val model: WorkspaceSeedModel,
    val event: String = "kast_workspace_seed_model",
)

/** A workspace's saved Gradle model: the workspace root it names and the system directory that holds it. */
internal data class SavedGradleModel(val workspace: Path, val system: Path, val gradleHome: Path)

/**
 * Gives an unpublished [recipient] the imported Gradle model of [donor], a sibling workspace whose index it just
 * received. [target] is the recipient's system directory. Gradle sync is the largest cost of a new worktree, and a
 * sibling of the same repository usually has the same build inputs. The files keep naming the donor's root: the Host
 * moves them before the project opens, because only it can rewrite the binary external model. The caller proves that
 * nothing writes [donor] meanwhile: a stopped donor's idle lease, or the lock of the snapshot slot that saved it.
 */
internal fun seedSiblingGradleModel(
    donor: SavedGradleModel,
    recipient: AdmittedContainer,
    target: Path,
): WorkspaceSeedModel {
    val donorLayout = IndexProjectLayout(donor.workspace)
    val outcome =
        when (val files = donorLayout.relocatable(donor.system, donor.gradleHome)) {
            null -> WorkspaceSeedModel.NO_COMPLETE_MODEL
            else ->
                when (val written = writeModelFiles(files, target, moved(donorLayout, recipient))) {
                    null -> WorkspaceSeedModel.COPY_FAILED
                    else ->
                        writeRelocationRecord(target, written) {
                            GradleModelRelocationRecord(donor.workspace.toString(), recipient.workspace.toString(), it)
                        }
                }
        }
    System.err.println(containerJson.encodeToString(WorkspaceSeedModelProgress(outcome)))
    return outcome
}

/**
 * Saves the complete Gradle model of [donor], a stopped workspace, under [model] in its own layout, so that a later
 * sibling can receive it while the donor runs again. False when the donor has no complete model or a write failed;
 * nothing is left under [model] then.
 */
internal fun saveSnapshotGradleModel(donor: SavedGradleModel, model: Path): Boolean {
    val files = IndexProjectLayout(donor.workspace).relocatable(donor.system, donor.gradleHome) ?: return false
    return try {
        Files.createDirectory(model, PosixFilePermissions.asFileAttribute(containerDirectoryMode))
        // The slot keeps every file at its own name, so the saved model is complete in the donor's layout.
        writeModelFiles(files, model) { ProjectFilePlacement.Moved(it) } != null
    } catch (_: IOException) {
        false
    } catch (_: SecurityException) {
        false
    }
}

/**
 * After a snapshot slot gave [staged] its index, gives it the Gradle model that the slot saved from a sibling of the
 * same repository, as a stopped donor would. The caller holds the slot's lock. The donor itself may run again by now.
 */
internal fun seedSnapshotGradleModel(
    record: WorkspaceSeedSnapshotRecord,
    snapshot: Path,
    affinity: WorkspaceSeedAffinity,
    seeded: WorkspaceSeedResult,
    staged: StagedContainerCreation,
    target: Path,
) {
    val root = record.modelRoot ?: return
    if (seeded !is WorkspaceSeedResult.SnapshotSeeded) return
    when (affinity) {
        WorkspaceSeedAffinity.SAME_BUILD_INPUTS,
        WorkspaceSeedAffinity.SAME_REPOSITORY -> {
            val model = snapshot.resolve(WorkspaceSeedSnapshots.SNAPSHOT_MODEL)
            val saved = SavedGradleModel(snapshot.fileSystem.getPath(root), model, staged.creation.gradleHome)
            seedSiblingGradleModel(saved, staged.container, target)
        }
        WorkspaceSeedAffinity.SAME_WORKSPACE,
        WorkspaceSeedAffinity.COMPATIBLE,
        WorkspaceSeedAffinity.UNRECORDED -> Unit
    }
}

private fun moved(donor: IndexProjectLayout, recipient: AdmittedContainer): (String) -> ProjectFilePlacement {
    val target = IndexProjectLayout(recipient.workspace)
    return { donor.relocated(it, target) }
}

/** Writes every selected file at its [placement]; the names written, or null after a failure. */
private fun writeModelFiles(
    files: IndexProjectFiles,
    system: Path,
    placement: (String) -> ProjectFilePlacement,
): List<String>? {
    val written = mutableListOf<String>()
    try {
        for (name in files.names.sorted()) {
            if (!writeMoved(files, name, placement(name), system, written)) return discard(system, written)
        }
    } catch (_: IOException) {
        return discard(system, written)
    } catch (_: SecurityException) {
        return discard(system, written)
    }
    return written
}

private fun writeRelocationRecord(
    system: Path,
    written: List<String>,
    record: (List<String>) -> GradleModelRelocationRecord,
): WorkspaceSeedModel =
    try {
        writeContainerRecord(GradleModelRelocationRecord.path(system), record(written))
        WorkspaceSeedModel.RELOCATABLE
    } catch (_: IOException) {
        discard(system, written)
        WorkspaceSeedModel.COPY_FAILED
    } catch (_: SecurityException) {
        discard(system, written)
        WorkspaceSeedModel.COPY_FAILED
    }

/** Writes one selected file at its place in the recipient's layout. False for a file outside both layouts. */
private fun writeMoved(
    files: IndexProjectFiles,
    name: String,
    placement: ProjectFilePlacement,
    system: Path,
    written: MutableList<String>,
): Boolean =
    when (placement) {
        ProjectFilePlacement.RootBound -> true
        ProjectFilePlacement.Foreign -> false
        is ProjectFilePlacement.Moved -> {
            val file = system.resolve(placement.name)
            createPrivateDirectories(system, file.parent)
            Files.newOutputStream(file, CREATE_NEW, WRITE).use { files.write(name, it) }
            written.add(placement.name)
            true
        }
    }

private fun createPrivateDirectories(system: Path, directory: Path) {
    if (Files.isDirectory(directory, NOFOLLOW_LINKS)) return
    createPrivateDirectories(system, directory.parent)
    if (!directory.startsWith(system)) throw IOException("Project storage escapes the system directory")
    Files.createDirectory(directory, PosixFilePermissions.asFileAttribute(containerDirectoryMode))
}

/** Removes what a failed write left. The record was never written, so the Host never reads a partial model. */
private fun discard(system: Path, written: List<String>): Nothing? {
    for (name in written) {
        try {
            Files.deleteIfExists(system.resolve(name))
        } catch (_: IOException) {
            // A file left here is not named by any relocation record, so nothing reads it.
        }
    }
    return null
}
