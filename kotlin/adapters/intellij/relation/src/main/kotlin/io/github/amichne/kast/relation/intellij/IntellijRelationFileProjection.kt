package io.github.amichne.kast.relation.intellij

import com.intellij.openapi.project.Project
import com.intellij.openapi.vfs.VirtualFile
import io.github.amichne.kast.kernel.Refinement
import io.github.amichne.kast.symbol.contract.SymbolDiscoveryFileIdentity
import io.github.amichne.kast.workspace.contract.CanonicalWorkspaceRoot
import io.github.amichne.kast.workspace.intellij.read.IntellijProjectSourceMembership

/**
 * Detachment consumes nullable native path observations once and returns a closed exact file outcome. A class file of a
 * library is no file of the workspace, also when the directory of the library is below the workspace root.
 */
internal fun detachRelationFile(
    project: Project,
    file: VirtualFile,
    workspaceRoot: CanonicalWorkspaceRoot,
): IntellijDetachedRelationFile {
    val native =
        if (IntellijProjectSourceMembership.isCompiledLibraryFile(project, file)) null
        else
            when (val classified = relationNativePath(file)) {
                is IntellijRelationNativePath.Absolute -> classified.value
                IntellijRelationNativePath.Relative,
                IntellijRelationNativePath.Unavailable -> null
            }
    return when (
        val detached =
            SymbolDiscoveryFileIdentity.fromBoundary(
                workspaceRoot,
                native,
                file.url,
            )
    ) {
        is Refinement.Refined -> IntellijDetachedRelationFile.Found(detached.value)
        is Refinement.Rejected -> IntellijDetachedRelationFile.Unsupported
    }
}
