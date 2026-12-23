package io.github.amichne.kast.workspace.intellij.read

import com.intellij.openapi.project.Project
import io.github.amichne.kast.kernel.ReadLimits
import io.github.amichne.kast.kernel.Refinement
import io.github.amichne.kast.workspace.contract.CanonicalWorkspaceRoot
import io.github.amichne.kast.workspace.contract.ModelOwnedSourceRoot
import java.nio.file.Path

/**
 * The imported Gradle ownership set against the IDE model, for the Host's saved-import reuse decision. It is the
 * capture a semantic read admits, taken without waiting for indexes: the decision runs while the project opens.
 *
 * The imported model owns declared source directories whether or not they existed at import, while the IDE model holds
 * only those that did. A directory a build creates later, such as generated source, stays owned but outside the IDE
 * model until the workspace is imported again.
 */
class ImportedSourceRootAdmission internal constructor(private val scope: NamedGradleSourceScope) {
    val workspaceRoot: CanonicalWorkspaceRoot
        get() = scope.model.workspaceRoot

    /** Every root the imported model owns; a deeper owner keeps its files from a shallower one. */
    val owners: List<ModelOwnedSourceRoot>
        get() = scope.model.sourceRoots + scope.vacantRoots

    /**
     * Owned roots the IDE model does not admit as code roots, whatever their source set or provenance. Roots of a
     * source set that had no code folder at import are among them.
     */
    val unadmitted: List<ModelOwnedSourceRoot> = scope.unadmittedRoots() + scope.vacantRoots

    /** Whether [path] lies under a root the imported or IDE model excludes, as for a semantic read. */
    fun excludes(path: Path): Boolean = scope.excludes(path)

    companion object {
        suspend fun capture(
            project: Project,
            root: CanonicalWorkspaceRoot,
            limits: ReadLimits,
        ): Refinement<ImportedSourceRootAdmission, NamedGradleSourceScopeFailure> =
            when (
                val captured =
                    LiveNamedGradleSourceScopeCapture.capture(
                        project,
                        root,
                        limits = limits,
                        indexes = NamedGradleCaptureIndexes.NOT_REQUIRED,
                    )
            ) {
                is Refinement.Refined -> Refinement.Refined(ImportedSourceRootAdmission(captured.value))
                is Refinement.Rejected -> captured
            }
    }
}
