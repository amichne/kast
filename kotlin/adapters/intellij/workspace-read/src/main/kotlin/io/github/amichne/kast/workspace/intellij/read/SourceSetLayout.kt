package io.github.amichne.kast.workspace.intellij.read

import io.github.amichne.kast.workspace.contract.WorkspaceSourceRootBoundary
import io.github.amichne.kast.workspace.contract.WorkspaceSourceRootKind
import io.github.amichne.kast.workspace.contract.WorkspaceSourceRootProvenance
import java.nio.file.Files
import java.nio.file.Path

/**
 * Where a multiplatform build puts the source of its source sets: [before]`/NAME/`[after] below each Gradle project.
 * The source set is NAME with [suffix]. For example, `common/src` of `commonMain` gives `NAME/src` and `Main`.
 */
internal data class SourceSetLayout(
    private val before: String,
    private val after: String,
    private val suffix: String,
    private val kind: WorkspaceSourceRootKind,
) {
    /** The directories of [project] with this layout that exist, except in [builds], which have their own source. */
    fun directories(project: CachedGradleProject, builds: Set<Path>): List<WorkspaceSourceRootBoundary> =
        UnreadSourceFiles.childDirectories(UnreadSourceFiles.projectDirectory(project).resolve(before).normalize())
            .filterNot { it in builds || it == UnreadSourceFiles.buildDirectory(project) }
            .map { it to it.resolve(after).normalize() }
            .filter { (named, directory) -> Files.isDirectory(directory) && !UnreadSourceFiles.isBuild(named) }
            .map { (named, directory) -> project.unreadDirectory("${named.fileName}$suffix", directory, kind) }

    companion object {
        private val SUFFIXES = listOf("", "Main", "Test")

        /** The layouts that [root], an imported directory of [project], shows. Most directories show one. */
        fun of(project: CachedGradleProject, root: WorkspaceSourceRootBoundary): List<SourceSetLayout> {
            val directory = UnreadSourceFiles.projectDirectory(project)
            if (root.provenance != WorkspaceSourceRootProvenance.AUTHORED || !root.sourceRoot.startsWith(directory))
                return emptyList()
            val names = directory.relativize(root.sourceRoot).map(Path::toString)
            return SUFFIXES.filter(root.sourceSetName::endsWith).mapNotNull { suffix ->
                val index = names.lastIndexOf(root.sourceSetName.removeSuffix(suffix))
                // A directory that is only the name has no layout: each folder of the project would match.
                if (index < 0 || names.size == 1) null
                else
                    SourceSetLayout(
                        before = names.take(index).joinToString("/"),
                        after = names.drop(index + 1).joinToString("/"),
                        suffix = suffix,
                        kind = root.sourceKind,
                    )
            }
        }
    }
}

/**
 * The directories that have the layout of an imported multiplatform source set, and that no source set of the import
 * names. A build can remove targets when an IDE imports it, so the import of `common/src` and `jvm/src` says nothing
 * about `posix/src`. A directory that contains source of the import, or that is in it, is not one of these.
 */
internal fun removedTargetDirectories(
    projects: List<CachedGradleProject>,
    read: Map<GradleProjectDirectory, GradleProjectSourceModel>,
    imported: List<ImportedProjectRoots>,
): List<WorkspaceSourceRootBoundary> {
    val layouts =
        imported
            .filter { read[it.project.directory] == GradleProjectSourceModel.MULTIPLATFORM }
            .flatMap { source -> source.code.flatMap { SourceSetLayout.of(source.project, it) } }
            .distinct()
    if (layouts.isEmpty()) return emptyList()
    val builds = projects.mapTo(HashSet(), UnreadSourceFiles::projectDirectory)
    val known = imported.flatMap { source -> source.code.map { it.sourceRoot } + source.excluded }.toSet()
    return projects
        .filter { read[it.directory] != GradleProjectSourceModel.WHOLE }
        .flatMap { project -> layouts.flatMap { it.directories(project, builds) } }
        .distinctBy { it.sourceRoot }
        .filterNot { found ->
            known.any { it.startsWith(found.sourceRoot) || found.sourceRoot.startsWith(it) }
        }
}

/** The directories that the import gives to one module of [project]. */
internal data class ImportedProjectRoots(
    val project: CachedGradleProject,
    val code: List<WorkspaceSourceRootBoundary>,
    val excluded: Set<Path>,
) {
    companion object {
        fun of(project: CachedGradleProject, captured: CapturedSelectedGradleModuleRoots) =
            ImportedProjectRoots(project, captured.entries + captured.vacantRoots, captured.excludedRoots)
    }
}
