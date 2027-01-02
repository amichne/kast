package io.github.amichne.kast.workspace.intellij.read

import io.github.amichne.kast.symbol.contract.SymbolDiscoveryConstraints
import io.github.amichne.kast.symbol.contract.SymbolDiscoveryContainment
import io.github.amichne.kast.symbol.contract.SymbolDiscoverySourceSets
import io.github.amichne.kast.symbol.contract.SymbolSearchScope
import io.github.amichne.kast.symbol.contract.SymbolSourceKindPolicy
import io.github.amichne.kast.workspace.contract.CanonicalWorkspaceRoot
import io.github.amichne.kast.workspace.contract.GradleProjectIdentity
import io.github.amichne.kast.workspace.contract.WorkspaceSourceRootBoundary
import io.github.amichne.kast.workspace.contract.WorkspaceSourceRootKind
import io.github.amichne.kast.workspace.contract.WorkspaceSourceSetName
import java.nio.file.Path

/** The Git submodules that are not checked out and that hold source of the selected build. */
class AbsentSubmodules internal constructor(private val submodules: List<AbsentSubmodule>) {
    val directories: List<Path>
        get() = submodules.map(AbsentSubmodule::directory)

    /** Each submodule in the selected scope. No text shows what it holds, so a row of almost each read can be in it. */
    internal fun sites(
        workspace: CanonicalWorkspaceRoot,
        scope: SymbolSearchScope,
        constraints: SymbolDiscoveryConstraints,
        evidence: UnreadSourceEvidence,
    ): List<UnreadSourceSite> =
        submodules
            .filter { evidence.canBeInAnotherProject() && it.isIn(scope, constraints.sourceSets) }
            .filter { it.meets(workspace, constraints) }
            .map { UnreadSourceSite(it.directory, 0, 1) }

    companion object {
        val None: AbsentSubmodules = AbsentSubmodules(emptyList())
    }
}

/** What one project can have in a submodule that is not checked out. */
internal sealed interface AbsentSource {
    val project: CachedGradleProject

    /** The submodule holds the directory of the project, so its build script and each source set can be there. */
    data class WholeProject(override val project: CachedGradleProject) : AbsentSource

    /** The submodule holds a code directory of [sourceSet] or is in one. */
    data class OfSourceSet(
        override val project: CachedGradleProject,
        val sourceSet: String,
        val kind: WorkspaceSourceRootKind,
    ) : AbsentSource
}

/** A submodule that is not checked out. Git leaves an empty [directory], where projects have [sources]. */
internal class AbsentSubmodule(val directory: Path, private val sources: List<AbsentSource>) {
    fun isIn(scope: SymbolSearchScope, sourceSets: SymbolDiscoverySourceSets): Boolean = sources.any { source ->
        source.isSelected(scope.sourceKinds, sourceSets) &&
            when (scope) {
                // The name of a module does not show if its project has source in this submodule.
                is SymbolSearchScope.Module,
                is SymbolSearchScope.Workspace -> true
                is SymbolSearchScope.GradleProject -> source.isOf(scope.project)
                is SymbolSearchScope.SourceSet -> source.isOf(scope.project) && source.isOf(scope.sourceSet)
                // An absent submodule holds no file that a read can name.
                is SymbolSearchScope.ExactFile -> false
            }
    }

    /** Whether a file of this submodule can be in the selected directory. */
    fun meets(workspace: CanonicalWorkspaceRoot, constraints: SymbolDiscoveryConstraints): Boolean {
        val selected = constraints.directory
        if (selected == null) return true
        val requested = selected.requestedPath(workspace)
        return requested.startsWith(directory) ||
            when (selected.containment) {
                SymbolDiscoveryContainment.DIRECT -> false
                SymbolDiscoveryContainment.DESCENDANTS -> directory.startsWith(requested)
            }
    }

    private fun AbsentSource.isSelected(kinds: SymbolSourceKindPolicy, sets: SymbolDiscoverySourceSets): Boolean =
        when (this) {
            is AbsentSource.WholeProject -> true
            is AbsentSource.OfSourceSet -> kinds.selects(kind)
        } &&
            when (sets) {
                SymbolDiscoverySourceSets.All -> true
                is SymbolDiscoverySourceSets.Exact -> sets.values.any { isOf(it) }
            }

    private fun AbsentSource.isOf(selected: GradleProjectIdentity): Boolean =
        project.project.path == selected.projectPath.value

    private fun AbsentSource.isOf(selected: WorkspaceSourceSetName): Boolean =
        when (this) {
            is AbsentSource.WholeProject -> true
            is AbsentSource.OfSourceSet -> sourceSet == selected.value
        }
}

/** Source of another project cannot use a private declaration. */
private fun UnreadSourceEvidence.canBeInAnotherProject(): Boolean =
    when (this) {
        is UnreadSourceEvidence.OfPrivate -> false
        UnreadSourceEvidence.Declarations,
        is UnreadSourceEvidence.NamedDeclarations,
        is UnreadSourceEvidence.Names,
        is UnreadSourceEvidence.NamesOrSyntax,
        is UnreadSourceEvidence.Text -> true
    }

/**
 * Each submodule in [workspace] that is not checked out and that can hold source of one of [projects]: it holds the
 * directory of the project or a code directory, or it is in a code directory. The model of a project declares code
 * directories, and [imported] has those that only the multiplatform import knows. A submodule that no project uses,
 * such as one with documents, is not here, and neither is a resource directory: no read needs them. An answer cannot
 * name a submodule outside [workspace].
 */
internal fun absentSubmodules(
    workspace: CanonicalWorkspaceRoot,
    projects: List<CachedGradleProject>,
    imported: List<ImportedProjectRoots> = emptyList(),
): AbsentSubmodules {
    val roots = imported.groupBy({ it.project.directory }) { it.code }
    val directories = projects.map { project ->
        ProjectSourceDirectories(project, roots[project.directory].orEmpty().flatten())
    }
    val absent =
        directories
            .flatMap(ProjectSourceDirectories::all)
            .flatMapTo(sortedSetOf()) { directory -> generateSequence(directory) { it.parent } }
            .flatMap(UnreadSourceFiles::absentSubmodules)
            .filter { it.startsWith(it.fileSystem.getPath(workspace.value)) }
            .distinct()
            .sorted()
    return AbsentSubmodules(
        absent.mapNotNull { submodule ->
            val sources = directories.flatMap { it.sourcesIn(submodule) }
            if (sources.isEmpty()) null else AbsentSubmodule(submodule, sources)
        }
    )
}

/** The directory of [project] and its code directories. A read has no row in a resource directory. */
private class ProjectSourceDirectories(
    val project: CachedGradleProject,
    imported: List<WorkspaceSourceRootBoundary>,
) {
    private val home: Path = UnreadSourceFiles.projectDirectory(project)
    private val code: Map<Path, List<AbsentSource.OfSourceSet>> =
        (declared() + imported.map { it.sourceRoot.normalize() to source(it.sourceSetName, it.sourceKind) }).groupBy(
            { it.first },
            { it.second },
        )

    val all: List<Path> = listOf(home) + code.keys

    private fun declared(): List<Pair<Path, AbsentSource.OfSourceSet>> =
        project.project.sourceSetModel.sourceSets.values.flatMap { sourceSet ->
            sourceSet.sources
                .filterKeys { type -> !type.isResource && !type.isExcluded }
                .flatMap { (type, directories) ->
                    val kind = if (type.isTest) WorkspaceSourceRootKind.TEST else WorkspaceSourceRootKind.PRODUCTION
                    directories.srcDirs.map {
                        project.build.path.resolve(it.path).normalize() to source(sourceSet.name, kind)
                    }
                }
        }

    private fun source(sourceSet: String, kind: WorkspaceSourceRootKind) =
        AbsentSource.OfSourceSet(project, sourceSet, kind)

    /** A submodule in the directory of the project, but in no code directory, can hold anything, such as documents. */
    fun sourcesIn(submodule: Path): List<AbsentSource> =
        if (home.startsWith(submodule)) listOf(AbsentSource.WholeProject(project))
        else code.filterKeys { it.startsWith(submodule) || submodule.startsWith(it) }.values.flatten().distinct()
}
