package io.github.amichne.kast.workspace.intellij.read

import io.github.amichne.kast.workspace.contract.WorkspaceSourceRootBoundary
import io.github.amichne.kast.workspace.contract.WorkspaceSourceRootKind
import io.github.amichne.kast.workspace.contract.WorkspaceSourceRootProvenance
import java.io.IOException
import java.nio.file.DirectoryStream
import java.nio.file.Files
import java.nio.file.Path

/** How much of one Gradle project's source the Gradle import describes. */
internal enum class GradleProjectSourceModel {
    /** Each source set that the build compiles is in the imported model, so another directory holds no source of it. */
    WHOLE,

    /**
     * A multiplatform project. The import has no source set for a target that it cannot read on this machine, such as
     * an Apple target on Linux or an Android target.
     */
    MULTIPLATFORM,
}

/**
 * The conventional source directories, `src/SOURCE_SET/kotlin` and `src/SOURCE_SET/java`, that the import cannot read:
 * those of a Gradle project without an imported source set, and those that no imported source set of a multiplatform
 * project names. A new import gives the same result, so an answer that needs one of them is incomplete, not stale.
 */
internal fun unreadGradleSourceDirectories(
    projects: List<CachedGradleProject>,
    read: Map<GradleProjectDirectory, GradleProjectSourceModel>,
): List<WorkspaceSourceRootBoundary> =
    projects
        .filter { read[it.directory] != GradleProjectSourceModel.WHOLE }
        .flatMap { project ->
            directories(project.project.projectDir.toPath().resolve("src")).flatMap { sourceSet ->
                listOf("kotlin", "java").map(sourceSet::resolve).filter(Files::isDirectory).map { directory ->
                    project.unreadDirectory(sourceSet.fileName.toString(), directory)
                }
            }
        }

private fun CachedGradleProject.unreadDirectory(sourceSet: String, directory: Path): WorkspaceSourceRootBoundary =
    WorkspaceSourceRootBoundary(
        ideaModuleName = "${project.name}.$sourceSet",
        linkedBuildRoot = build.path,
        gradleProjectPath = project.path,
        sourceSetName = sourceSet,
        sourceRoot = directory,
        sourceKind =
            if (sourceSet.startsWith("test") || sourceSet.endsWith("Test") || sourceSet.startsWith("androidTest"))
                WorkspaceSourceRootKind.TEST
            else WorkspaceSourceRootKind.PRODUCTION,
        provenance = WorkspaceSourceRootProvenance.AUTHORED,
    )

private fun directories(parent: Path): List<Path> =
    try {
        if (!Files.isDirectory(parent)) emptyList()
        else
            Files.newDirectoryStream(parent, DirectoryStream.Filter(Files::isDirectory)).use { children ->
                children.sortedBy { it.fileName.toString() }
            }
    } catch (_: IOException) {
        emptyList()
    }
