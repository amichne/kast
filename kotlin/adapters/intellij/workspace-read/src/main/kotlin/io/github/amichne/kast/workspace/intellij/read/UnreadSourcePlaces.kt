package io.github.amichne.kast.workspace.intellij.read

import io.github.amichne.kast.workspace.contract.CanonicalWorkspaceRoot
import io.github.amichne.kast.workspace.contract.ModelOwnedSourceRoot
import io.github.amichne.kast.workspace.contract.WorkspaceSourceRootBoundary

/**
 * The facts of the imported model that tell where source without compiler facts can be.
 *
 * No event of the IDE reports a new directory in such a place, because the IDE refreshes only what the import names. So
 * a captured scope keeps these places, and each read asks the disk which of them exist.
 */
internal class UnreadSourcePlaces(
    private val projects: List<CachedGradleProject>,
    private val read: Map<GradleProjectDirectory, GradleProjectSourceModel>,
    private val imported: List<ImportedProjectRoots>,
) {
    /** The directories that exist now. The caller removes those that a module reads. */
    fun directories(): List<WorkspaceSourceRootBoundary> =
        declaredGradleSourceDirectories(projects) +
            unreadGradleSourceDirectories(projects, read) +
            removedTargetDirectories(projects, read, imported)

    /** The submodules in [workspace] that are not checked out now. */
    fun absentSubmodules(workspace: CanonicalWorkspaceRoot): AbsentSubmodules =
        absentSubmodules(workspace, projects, imported)

    companion object {
        /** A model without a project has no place for source. */
        val None: UnreadSourcePlaces = UnreadSourcePlaces(emptyList(), emptyMap(), emptyList())
    }
}

/**
 * The source of the selected build that the disk held, and no import read, when one read looked.
 *
 * [roots] hold source that no import can read. A new import does not change that, so a read whose rows could be there
 * is incomplete. [absentSubmodules] can hold source of the build, but Git did not check them out.
 */
internal class UnreadSourceDirectories(
    val roots: List<ModelOwnedSourceRoot>,
    val absentSubmodules: AbsentSubmodules,
)
