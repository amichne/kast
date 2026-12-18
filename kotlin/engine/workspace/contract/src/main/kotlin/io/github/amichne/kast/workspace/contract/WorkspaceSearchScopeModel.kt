package io.github.amichne.kast.workspace.contract

import io.github.amichne.kast.kernel.Refinement
import java.nio.file.Path

enum class ImportedWorkspaceModelState {
    COMPLETE,
    INCOMPLETE,
}

enum class WorkspaceSourceRootProvenance {
    AUTHORED,
    GENERATED,
    UNKNOWN,
}

enum class WorkspaceSourceRootKind {
    PRODUCTION,
    TEST,
    UNKNOWN,
}

/**
 * Raw Gradle project-model source-root observation. Primitives are retained only at this workspace-model boundary and
 * are refined by [WorkspaceSearchScopeModel.compile].
 */
data class WorkspaceSourceRootBoundary(
    val ideaModuleName: String,
    val linkedBuildRoot: Path,
    val gradleProjectPath: String,
    val sourceSetName: String,
    val sourceRoot: Path,
    val sourceKind: WorkspaceSourceRootKind,
    val provenance: WorkspaceSourceRootProvenance,
)

enum class WorkspaceSearchScopeModelFailure {
    MODEL_INCOMPLETE,
    INVALID_IDEA_MODULE_NAME,
    INVALID_LINKED_BUILD_ROOT,
    LINKED_BUILD_ROOT_OUTSIDE_WORKSPACE,
    INVALID_GRADLE_PROJECT_PATH,
    INVALID_SOURCE_SET_NAME,
    INVALID_SOURCE_ROOT,
    SOURCE_ROOT_OUTSIDE_WORKSPACE,
    UNKNOWN_SOURCE_ROOT_KIND,
    UNKNOWN_SOURCE_ROOT_PROVENANCE,
    AMBIGUOUS_SOURCE_ROOT_OWNER,
    INCOHERENT_SOURCE_ROOT_KIND,
    INCOHERENT_SOURCE_ROOT_PROVENANCE,
}

@JvmInline value class WorkspaceModuleIdentity internal constructor(val value: String)

@JvmInline value class WorkspaceRelativeGradleBuildRoot internal constructor(val value: String)

@JvmInline value class GradleProjectPath internal constructor(val value: String)

@JvmInline
value class WorkspaceSourceSetName private constructor(val value: String) {
    companion object {
        /** Refines boundary text to a non-blank exact name; adapters alone extract its spelling. */
        fun parse(raw: String): Refinement<WorkspaceSourceSetName, WorkspaceSourceSetNameFailure> =
            if (raw.isBlank()) Refinement.Rejected(WorkspaceSourceSetNameFailure.BLANK)
            else Refinement.Refined(WorkspaceSourceSetName(raw))
    }
}

enum class WorkspaceSourceSetNameFailure {
    BLANK
}

@JvmInline value class CanonicalSourceRoot internal constructor(val value: String)

/**
 * Owned source roots of one model that hold source the IDE model never imported, in imported-model order. At least one
 * is named: the first root is a separate field, so an empty set cannot be built.
 */
@ConsistentCopyVisibility
data class UnimportedSourceRoots
private constructor(
    val workspaceRoot: CanonicalWorkspaceRoot,
    val first: ModelOwnedSourceRoot,
    val rest: List<ModelOwnedSourceRoot>,
) {
    val roots: List<ModelOwnedSourceRoot>
        get() = listOf(first) + rest

    companion object {
        /** [first] and [rest] are roots of [model], so their relative paths start at its workspace. */
        fun of(
            model: WorkspaceSearchScopeModel,
            first: ModelOwnedSourceRoot,
            rest: List<ModelOwnedSourceRoot>,
        ): UnimportedSourceRoots = UnimportedSourceRoots(model.workspaceRoot, first, rest)
    }
}

@ConsistentCopyVisibility
data class GradleProjectIdentity
internal constructor(
    val buildRoot: WorkspaceRelativeGradleBuildRoot,
    val projectPath: GradleProjectPath,
)

@ConsistentCopyVisibility
data class ModelOwnedSourceRoot
internal constructor(
    val module: WorkspaceModuleIdentity,
    val project: GradleProjectIdentity,
    val sourceSet: WorkspaceSourceSetName,
    val sourceRoot: CanonicalSourceRoot,
    val sourceKind: WorkspaceSourceRootKind,
    val provenance: WorkspaceSourceRootProvenance,
    /** [sourceRoot] below the model's workspace, which compilation proved contains it. */
    val workspaceRelativeRoot: WorkspaceRelativeSourceRoot,
)

sealed interface WorkspaceSearchScopeModelCompilation {
    data class Compiled(val model: WorkspaceSearchScopeModel) : WorkspaceSearchScopeModelCompilation

    @ConsistentCopyVisibility
    data class Rejected internal constructor(val failures: Set<WorkspaceSearchScopeModelFailure>) :
        WorkspaceSearchScopeModelCompilation
}

/**
 * Detached proof of complete, coherent Gradle project-model ownership for source roots below one exact canonical
 * workspace.
 */
class WorkspaceSearchScopeModel
private constructor(
    val workspaceRoot: CanonicalWorkspaceRoot,
    sourceRoots: List<ModelOwnedSourceRoot>,
) {
    val sourceRoots: List<ModelOwnedSourceRoot> = sourceRoots.toList()

    companion object {
        /**
         * Proof transition: CanonicalWorkspaceRoot + ImportedWorkspaceModelState +
         * Iterable<WorkspaceSourceRootBoundary> to WorkspaceSearchScopeModelCompilation.
         *
         * A compiled result establishes complete model admission, normalized workspace-contained roots, strong
         * build/project/source-set identities, known production/test kind and provenance, and one coherent Gradle
         * project owner per exact source root. [WorkspaceSearchScopeModelFailure] is the closed expected failure. Raw
         * paths and names may be extracted only by the physical project-model adapter that calls this boundary.
         */
        fun compile(
            workspaceRoot: CanonicalWorkspaceRoot,
            modelState: ImportedWorkspaceModelState,
            boundaries: Iterable<WorkspaceSourceRootBoundary>,
        ): WorkspaceSearchScopeModelCompilation {
            if (modelState == ImportedWorkspaceModelState.INCOMPLETE) {
                return WorkspaceSearchScopeModelCompilation.Rejected(
                    setOf(WorkspaceSearchScopeModelFailure.MODEL_INCOMPLETE)
                )
            }

            val failures = linkedSetOf<WorkspaceSearchScopeModelFailure>()
            val roots = boundaries.mapNotNull { boundary ->
                when (val refinement = refineBoundary(workspaceRoot, boundary)) {
                    is Refinement.Refined -> refinement.value
                    is Refinement.Rejected -> {
                        failures += refinement.failure
                        null
                    }
                }
            }
            roots.groupBy(ModelOwnedSourceRoot::sourceRoot).values.forEach { owners ->
                if (owners.map(ModelOwnedSourceRoot::project).distinct().size > 1) {
                    failures += WorkspaceSearchScopeModelFailure.AMBIGUOUS_SOURCE_ROOT_OWNER
                }
                if (owners.map(ModelOwnedSourceRoot::sourceKind).distinct().size > 1) {
                    failures += WorkspaceSearchScopeModelFailure.INCOHERENT_SOURCE_ROOT_KIND
                }
                if (owners.map(ModelOwnedSourceRoot::provenance).distinct().size > 1) {
                    failures += WorkspaceSearchScopeModelFailure.INCOHERENT_SOURCE_ROOT_PROVENANCE
                }
            }
            if (failures.isNotEmpty()) {
                return WorkspaceSearchScopeModelCompilation.Rejected(failures)
            }

            val orderedRoots =
                roots
                    .distinct()
                    .sortedWith(
                        compareBy(
                            { it.sourceRoot.value },
                            { it.project.buildRoot.value },
                            { it.project.projectPath.value },
                            { it.sourceSet.value },
                            { it.module.value },
                            { it.sourceKind.name },
                            { it.provenance.name },
                        )
                    )
            return WorkspaceSearchScopeModelCompilation.Compiled(WorkspaceSearchScopeModel(workspaceRoot, orderedRoots))
        }

        /**
         * Proof transition: CanonicalWorkspaceRoot + WorkspaceSourceRootBoundary to Refinement<ModelOwnedSourceRoot,
         * Set<WorkspaceSearchScopeModelFailure>>.
         *
         * Establishes strong model ownership plus known production/test kind and authored/generated provenance for one
         * source root without filesystem I/O. [WorkspaceSearchScopeModelFailure] is the closed expected failure, and
         * raw extraction remains confined to [compile].
         */
        private fun refineBoundary(
            workspaceRoot: CanonicalWorkspaceRoot,
            boundary: WorkspaceSourceRootBoundary,
        ): Refinement<ModelOwnedSourceRoot, Set<WorkspaceSearchScopeModelFailure>> {
            val failures = linkedSetOf<WorkspaceSearchScopeModelFailure>()
            val workspacePath = Path.of(workspaceRoot.value)
            val moduleName = boundary.ideaModuleName.trim()
            val projectPath = boundary.gradleProjectPath.trim()
            val sourceSetName = WorkspaceSourceSetName.parse(boundary.sourceSetName)

            if (moduleName.isEmpty()) {
                failures += WorkspaceSearchScopeModelFailure.INVALID_IDEA_MODULE_NAME
            }
            if (
                !boundary.linkedBuildRoot.isAbsolute || boundary.linkedBuildRoot.normalize() != boundary.linkedBuildRoot
            ) {
                failures += WorkspaceSearchScopeModelFailure.INVALID_LINKED_BUILD_ROOT
            } else if (!boundary.linkedBuildRoot.startsWith(workspacePath)) {
                failures += WorkspaceSearchScopeModelFailure.LINKED_BUILD_ROOT_OUTSIDE_WORKSPACE
            }
            if (!GRADLE_PROJECT_PATH.matches(projectPath)) {
                failures += WorkspaceSearchScopeModelFailure.INVALID_GRADLE_PROJECT_PATH
            }
            if (sourceSetName is Refinement.Rejected) {
                failures += WorkspaceSearchScopeModelFailure.INVALID_SOURCE_SET_NAME
            }
            if (!boundary.sourceRoot.isAbsolute || boundary.sourceRoot.normalize() != boundary.sourceRoot) {
                failures += WorkspaceSearchScopeModelFailure.INVALID_SOURCE_ROOT
            } else if (!boundary.sourceRoot.startsWith(workspacePath)) {
                failures += WorkspaceSearchScopeModelFailure.SOURCE_ROOT_OUTSIDE_WORKSPACE
            }
            if (boundary.provenance == WorkspaceSourceRootProvenance.UNKNOWN) {
                failures += WorkspaceSearchScopeModelFailure.UNKNOWN_SOURCE_ROOT_PROVENANCE
            }
            if (boundary.sourceKind == WorkspaceSourceRootKind.UNKNOWN) {
                failures += WorkspaceSearchScopeModelFailure.UNKNOWN_SOURCE_ROOT_KIND
            }
            if (failures.isNotEmpty()) {
                return Refinement.Rejected(failures)
            }

            val relativeBuildRoot =
                workspacePath.relativize(boundary.linkedBuildRoot).joinToString("/") { it.toString() }.ifEmpty { "." }
            val relativeSourceRoot =
                workspacePath.relativize(boundary.sourceRoot).joinToString("/") { it.toString() }.ifEmpty { "." }
            return Refinement.Refined(
                ModelOwnedSourceRoot(
                    module = WorkspaceModuleIdentity(moduleName),
                    project =
                        GradleProjectIdentity(
                            buildRoot = WorkspaceRelativeGradleBuildRoot(relativeBuildRoot),
                            projectPath = GradleProjectPath(projectPath),
                        ),
                    sourceSet =
                        when (sourceSetName) {
                            is Refinement.Refined -> sourceSetName.value
                            is Refinement.Rejected -> return Refinement.Rejected(failures)
                        },
                    sourceRoot = CanonicalSourceRoot(boundary.sourceRoot.toString()),
                    sourceKind = boundary.sourceKind,
                    provenance = boundary.provenance,
                    workspaceRelativeRoot = WorkspaceRelativeSourceRoot(relativeSourceRoot),
                )
            )
        }

        private val GRADLE_PROJECT_PATH = Regex(pattern = ":(?:[A-Za-z0-9_.-]+(?::[A-Za-z0-9_.-]+)*)?")
    }
}
