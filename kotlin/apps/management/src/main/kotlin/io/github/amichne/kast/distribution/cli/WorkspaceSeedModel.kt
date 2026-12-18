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

/** How the local Gradle model reached a new workspace. */
@Serializable
internal enum class WorkspaceSeedModel {
    /** The model files and a relocation record wait for the first Host, which decides whether the model is current. */
    @SerialName("RELOCATABLE") RELOCATABLE,

    /** A locally saved model returned to its own checkout, with no path changes. */
    @SerialName("RESTORED") RESTORED,

    /** The donor saved no complete model, or the model names a Gradle cache JAR that is gone. */
    @SerialName("NO_COMPLETE_MODEL") NO_COMPLETE_MODEL,

    /** The caller must discard the unpublished seed because a model file could not be written. */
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

/** Require the index and model to come from the same source on the first pass. */
internal enum class SeedRequirement {
    WITH_MODEL,
    INDEX_SUFFICES,
}

/** Selected under the source lock. Only a verified same-root archive carries project files inside its system tree. */
internal sealed interface SeedContents {
    val scope: WorkspaceSeedScope

    data object Index : SeedContents {
        override val scope = WorkspaceSeedScope.INDEX
    }

    data object PreparedArchive : SeedContents {
        override val scope = WorkspaceSeedScope.WORKSPACE
    }

    class LocalModel(val root: Path, val files: IndexProjectFiles) : SeedContents {
        override val scope = WorkspaceSeedScope.INDEX
    }
}

internal fun SavedGradleModel.contents(affinity: WorkspaceSeedAffinity): SeedContents =
    when (affinity) {
        WorkspaceSeedAffinity.SAME_WORKSPACE,
        WorkspaceSeedAffinity.SAME_BUILD_INPUTS,
        WorkspaceSeedAffinity.SAME_REPOSITORY ->
            when (val files = IndexProjectLayout(workspace).relocatable(system, gradleHome)) {
                null -> SeedContents.Index
                else -> SeedContents.LocalModel(workspace, files)
            }
        WorkspaceSeedAffinity.COMPATIBLE,
        WorkspaceSeedAffinity.UNRECORDED -> SeedContents.Index
    }

/** The model accompanies only its own successfully transferred index. The Host checks freshness on open. */
internal fun SeedContents.completeSeed(
    staged: StagedContainerCreation,
    affinity: WorkspaceSeedAffinity,
    transfer: WorkspaceSeedResult,
): WorkspaceSeedResult {
    if (transfer !is WorkspaceSeedResult.Seeded && transfer !is WorkspaceSeedResult.SnapshotSeeded) return transfer
    val outcome =
        when (this) {
            SeedContents.PreparedArchive -> return transfer
            SeedContents.Index ->
                when (affinity) {
                    WorkspaceSeedAffinity.SAME_WORKSPACE,
                    WorkspaceSeedAffinity.SAME_BUILD_INPUTS,
                    WorkspaceSeedAffinity.SAME_REPOSITORY -> WorkspaceSeedModel.NO_COMPLETE_MODEL
                    WorkspaceSeedAffinity.COMPATIBLE,
                    WorkspaceSeedAffinity.UNRECORDED -> return transfer
                }
            is SeedContents.LocalModel -> install(staged)
        }
    System.err.println(containerJson.encodeToString(WorkspaceSeedModelProgress(outcome)))
    // A same-root restore has no relocation marker to keep IntelliJ from reading a partial model.
    return if (outcome == WorkspaceSeedModel.COPY_FAILED) WorkspaceSeedResult.CloneFailed(WorkspaceSeedCloneStage.COPY)
    else transfer
}

private fun SeedContents.LocalModel.install(staged: StagedContainerCreation): WorkspaceSeedModel {
    val target = ContainerProfileRoot.of(staged.staging).system
    val recipient = staged.creation.workspace
    if (root == recipient) {
        val restored = writeModelFiles(files, target) { ProjectFilePlacement.Moved(it) }
        return if (restored == null) WorkspaceSeedModel.COPY_FAILED else WorkspaceSeedModel.RESTORED
    }
    val source = IndexProjectLayout(root)
    val destination = IndexProjectLayout(recipient)
    val written =
        writeModelFiles(files, target) { source.relocated(it, destination) } ?: return WorkspaceSeedModel.COPY_FAILED
    return writeRelocationRecord(target, GradleModelRelocationRecord(root.toString(), recipient.toString(), written))
}

/**
 * Saves the complete Gradle model of [donor], a stopped workspace, under [model] in its own layout, so that a later
 * sibling can receive it while the donor runs again. False when the donor has no complete model or a write failed; the
 * caller discards [model] then.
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

/** An archive's project payload stays at its original root. A local capture also supports worktree relocation. */
internal fun RankedSnapshotSlot.contents(snapshot: Path, staged: StagedContainerCreation): SeedContents {
    val workspace = staged.creation.workspace
    val gradle = staged.creation.gradleHome
    val project = record.project
    if (project != null) {
        return if (
            record.donor == staged.creation.id.text &&
                project.root == workspace.toString() &&
                IndexProjectLayout(workspace).canSeed(snapshot.resolve("system"), project, gradle)
        )
            SeedContents.PreparedArchive
        else SeedContents.Index
    }
    val original = record.modelRoot
    if (original == null) return SeedContents.Index
    val root = snapshot.fileSystem.getPath(original)
    if (!root.isAbsolute || root.normalize() != root || ContainerId.forWorkspace(root).text != record.donor)
        return SeedContents.Index
    val model = snapshot.resolve(WorkspaceSeedSnapshots.SNAPSHOT_MODEL)
    return SavedGradleModel(root, model, gradle).contents(affinity)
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
            if (!writeMoved(files, name, placement(name), system, written)) return null
        }
    } catch (_: IOException) {
        return null
    } catch (_: SecurityException) {
        return null
    }
    return written
}

private fun writeRelocationRecord(
    system: Path,
    record: GradleModelRelocationRecord,
): WorkspaceSeedModel =
    try {
        writeContainerRecord(GradleModelRelocationRecord.path(system), record)
        WorkspaceSeedModel.RELOCATABLE
    } catch (_: IOException) {
        WorkspaceSeedModel.COPY_FAILED
    } catch (_: SecurityException) {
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
            Files.newOutputStream(file, CREATE_NEW, WRITE).use {
                written.add(placement.name)
                files.write(name, it)
            }
            true
        }
    }

private fun createPrivateDirectories(system: Path, directory: Path) {
    if (Files.isDirectory(directory, NOFOLLOW_LINKS)) return
    createPrivateDirectories(system, directory.parent)
    if (!directory.startsWith(system)) throw IOException("Project storage escapes the system directory")
    Files.createDirectory(directory, PosixFilePermissions.asFileAttribute(containerDirectoryMode))
}
