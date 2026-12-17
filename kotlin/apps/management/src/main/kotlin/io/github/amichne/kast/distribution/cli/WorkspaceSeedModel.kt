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

/** Whether a new workspace received a stopped sibling's imported Gradle model to move to its own root. */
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

/**
 * Gives an unpublished [recipient] the imported Gradle model of [donor], a stopped sibling workspace whose index it
 * just received. [source] and [target] are their system directories. Gradle sync is the largest cost of a new worktree,
 * and a sibling of the same repository usually has the same build inputs. The files keep naming the donor's root: the
 * Host moves them before the project opens, because only it can rewrite the binary external model. The caller holds the
 * donor's idle lease.
 */
internal fun seedSiblingGradleModel(
    donor: AdmittedContainer,
    source: Path,
    recipient: AdmittedContainer,
    target: Path,
): WorkspaceSeedModel {
    val donorLayout = IndexProjectLayout(donor.workspace)
    val outcome =
        when (val files = donorLayout.relocatable(source, donor.owned.gradleHome)) {
            null -> WorkspaceSeedModel.NO_COMPLETE_MODEL
            else ->
                writeRelocatableModel(files, donorLayout, IndexProjectLayout(recipient.workspace), target) {
                    GradleModelRelocationRecord(donor.workspace.toString(), recipient.workspace.toString(), it)
                }
        }
    System.err.println(containerJson.encodeToString(WorkspaceSeedModelProgress(outcome)))
    return outcome
}

private fun writeRelocatableModel(
    files: IndexProjectFiles,
    donor: IndexProjectLayout,
    recipient: IndexProjectLayout,
    system: Path,
    record: (List<String>) -> GradleModelRelocationRecord,
): WorkspaceSeedModel {
    val written = mutableListOf<String>()
    try {
        for (name in files.names.sorted()) {
            if (!writeMoved(files, name, donor.relocated(name, recipient), system, written))
                return discard(system, written)
        }
        writeContainerRecord(GradleModelRelocationRecord.path(system), record(written))
    } catch (_: IOException) {
        return discard(system, written)
    } catch (_: SecurityException) {
        return discard(system, written)
    }
    return WorkspaceSeedModel.RELOCATABLE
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

private fun discard(system: Path, written: List<String>): WorkspaceSeedModel {
    for (name in written) {
        try {
            Files.deleteIfExists(system.resolve(name))
        } catch (_: IOException) {
            // The record was never written, so the Host never reads a partial model as moved.
        }
    }
    return WorkspaceSeedModel.COPY_FAILED
}
