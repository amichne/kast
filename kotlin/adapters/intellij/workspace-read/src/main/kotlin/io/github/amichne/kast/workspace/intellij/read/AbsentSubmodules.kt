package io.github.amichne.kast.workspace.intellij.read

import io.github.amichne.kast.symbol.contract.SymbolDiscoveryConstraints
import io.github.amichne.kast.symbol.contract.SymbolDiscoveryContainment
import io.github.amichne.kast.symbol.contract.SymbolSearchScope
import io.github.amichne.kast.workspace.contract.CanonicalWorkspaceRoot
import io.github.amichne.kast.workspace.contract.GradleProjectIdentity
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
            .filter { evidence.canBeInAnotherProject() && it.isIn(scope) && it.meets(workspace, constraints) }
            .map { UnreadSourceSite(it.directory, 0, 1) }

    companion object {
        val None: AbsentSubmodules = AbsentSubmodules(emptyList())
    }
}

/** A submodule that is not checked out. Git leaves an empty [directory], where [projects] have source. */
internal class AbsentSubmodule(val directory: Path, private val projects: List<CachedGradleProject>) {
    fun isIn(scope: SymbolSearchScope): Boolean =
        when (scope) {
            // The name of a module does not show if its project has source in this submodule.
            is SymbolSearchScope.Module,
            is SymbolSearchScope.Workspace -> true
            is SymbolSearchScope.GradleProject -> holdsSourceOf(scope.project)
            is SymbolSearchScope.SourceSet -> holdsSourceOf(scope.project)
            // An absent submodule holds no file that a read can name.
            is SymbolSearchScope.ExactFile -> false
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

    private fun holdsSourceOf(project: GradleProjectIdentity): Boolean = projects.any {
        it.project.path == project.projectPath.value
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
 * Each submodule in [workspace] that is not checked out and that holds the directory of one of [projects], or a code
 * directory that one of them declares. A submodule that no project uses, such as one with documents, is not here, and
 * neither is a resource directory: no read needs them. An answer cannot name a submodule outside [workspace].
 */
internal fun absentSubmodules(
    workspace: CanonicalWorkspaceRoot,
    projects: List<CachedGradleProject>,
): AbsentSubmodules {
    val directories = projects.associateWith { it.sourceDirectories() }
    val absent =
        directories.values
            .flatten()
            .flatMapTo(sortedSetOf()) { directory -> generateSequence(directory.parent) { it.parent } }
            .flatMap(UnreadSourceFiles::absentSubmodules)
            .filter { it.startsWith(it.fileSystem.getPath(workspace.value)) }
            .distinct()
            .sorted()
    return AbsentSubmodules(
        absent.mapNotNull { submodule ->
            val owners = projects.filter { project -> directories.getValue(project).any { it.startsWith(submodule) } }
            if (owners.isEmpty()) null else AbsentSubmodule(submodule, owners)
        }
    )
}

/** The directory of this project and its code directories. A read has no row in a resource directory. */
private fun CachedGradleProject.sourceDirectories(): List<Path> =
    listOf(UnreadSourceFiles.projectDirectory(this)) +
        project.sourceSetModel.sourceSets.values
            .flatMap { it.sources.filterKeys { type -> !type.isResource && !type.isExcluded }.values }
            .flatMap { directories -> directories.srcDirs.map { build.path.resolve(it.path).normalize() } }
