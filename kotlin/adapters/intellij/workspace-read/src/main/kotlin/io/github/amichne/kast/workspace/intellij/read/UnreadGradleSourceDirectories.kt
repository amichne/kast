package io.github.amichne.kast.workspace.intellij.read

import io.github.amichne.kast.workspace.contract.WorkspaceSourceRootBoundary
import io.github.amichne.kast.workspace.contract.WorkspaceSourceRootKind
import io.github.amichne.kast.workspace.contract.WorkspaceSourceRootProvenance
import java.nio.file.Files
import java.nio.file.Path

/**
 * The conventional source directories, such as `src/SOURCE_SET/kotlin`, that the import cannot read: those of a Gradle
 * project without an imported source set, those that no imported source set of a multiplatform project names, and those
 * for Groovy and Scala. A new import gives the same result, so an answer that needs one of them is incomplete, not
 * stale.
 */
internal fun unreadGradleSourceDirectories(
    projects: List<CachedGradleProject>,
    read: Map<GradleProjectDirectory, GradleProjectSourceModel>,
): List<WorkspaceSourceRootBoundary> = projects.flatMap { project ->
    val languages = if (read[project.directory] == GradleProjectSourceModel.WHOLE) OTHER else COMPILED + OTHER
    UnreadSourceFiles.sourceSetDirectories(project).flatMap { sourceSet ->
        languages.map(sourceSet::resolve).filter(Files::isDirectory).map { directory ->
            sourceSet.fileName.toString().let { name ->
                project.unreadDirectory(name, directory, conventionalKind(name))
            }
        }
    }
}

private val COMPILED = listOf("kotlin", "java")

/** An import can leave these out, and Kast has no compiler facts for them in each case. */
private val OTHER = listOf("groovy", "scala")

/**
 * The code directories that the Gradle model of [projects] declares and that exist. A source set of an Android build
 * variant that the import leaves out has no module, so only this model names it. The caller removes the directories
 * that a module reads.
 */
internal fun declaredGradleSourceDirectories(projects: List<CachedGradleProject>): List<WorkspaceSourceRootBoundary> =
    projects.flatMap { project ->
        project.project.sourceSetModel.sourceSets.values.flatMap { sourceSet ->
            sourceSet.sources
                .filterKeys { type -> !type.isResource && !type.isExcluded }
                .flatMap { (type, directories) ->
                    UnreadSourceFiles.existing(project, directories.srcDirs).map { directory ->
                        project.unreadDirectory(
                            sourceSet.name,
                            directory,
                            if (type.isTest) WorkspaceSourceRootKind.TEST else WorkspaceSourceRootKind.PRODUCTION,
                        )
                    }
                }
        }
    }

internal fun CachedGradleProject.unreadDirectory(
    sourceSet: String,
    directory: Path,
    kind: WorkspaceSourceRootKind,
): WorkspaceSourceRootBoundary =
    WorkspaceSourceRootBoundary(
        ideaModuleName = "${project.name}.$sourceSet",
        linkedBuildRoot = build.path,
        gradleProjectPath = project.path,
        sourceSetName = sourceSet,
        sourceRoot = directory,
        sourceKind = kind,
        provenance = WorkspaceSourceRootProvenance.AUTHORED,
    )

/** A source set without an import has only its name to show if it holds tests. */
internal fun conventionalKind(sourceSet: String): WorkspaceSourceRootKind =
    if (sourceSet.startsWith("test") || sourceSet.endsWith("Test") || sourceSet.startsWith("androidTest"))
        WorkspaceSourceRootKind.TEST
    else WorkspaceSourceRootKind.PRODUCTION
