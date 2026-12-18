package io.github.amichne.kast.symbol.intellij

import io.github.amichne.kast.workspace.contract.UnimportedSourceRoots
import io.github.amichne.kast.workspace.contract.WorkspaceSearchScopeModelFailure
import io.github.amichne.kast.workspace.intellij.read.IntellijReadCounter

/** Closed reasons a discovery scope cannot compile; each one reaches read diagnostics through [counter]. */
sealed interface IntellijSearchScopeFailure {
    @ConsistentCopyVisibility
    data class ProjectModelRejected internal constructor(val failures: Set<WorkspaceSearchScopeModelFailure>) :
        IntellijSearchScopeFailure

    data object LeaseRootMismatch : IntellijSearchScopeFailure

    data object OwnerNotInModel : IntellijSearchScopeFailure

    data object TargetProvenanceUnknown : IntellijSearchScopeFailure

    data object TargetOwnershipAmbiguous : IntellijSearchScopeFailure

    data object NoReadableSourceRoots : IntellijSearchScopeFailure

    /** An exact source-set selection names no source set the complete model owns; emptiness would be vacuous. */
    data object SourceSetsNotInModel : IntellijSearchScopeFailure

    /**
     * The directory restriction meets no source root the complete model imports. No source file the model owns lies
     * there, so no source in the workspace can be found there either.
     */
    data object DirectoryOutsideSourceRoots : IntellijSearchScopeFailure

    /**
     * The directory restriction meets imported source roots, but only ones this scope leaves out: another project,
     * another source set, or a source kind or provenance the policy excludes. Emptiness would be vacuous.
     */
    data object DirectoryInExcludedSourceRoots : IntellijSearchScopeFailure

    /** The directory restriction names a path that does not exist. Emptiness would be vacuous. */
    data object DirectoryAbsent : IntellijSearchScopeFailure

    /**
     * A selected source root that the imported Gradle model owns holds source files on disk, but the captured IDE model
     * does not contain that root, so no index covers those files. This happens when a conventional source directory is
     * created after the workspace import. Emptiness would be vacuous until the workspace is imported again. [roots]
     * names each such root.
     */
    data class SourceRootNotImported(val roots: UnimportedSourceRoots) : IntellijSearchScopeFailure
}

internal fun IntellijSearchScopeFailure.counter(): IntellijReadCounter =
    when (this) {
        is IntellijSearchScopeFailure.ProjectModelRejected,
        IntellijSearchScopeFailure.LeaseRootMismatch -> IntellijReadCounter.SCOPE_REJECTED_MODEL_UNAVAILABLE
        IntellijSearchScopeFailure.OwnerNotInModel,
        IntellijSearchScopeFailure.TargetProvenanceUnknown,
        IntellijSearchScopeFailure.TargetOwnershipAmbiguous -> IntellijReadCounter.SCOPE_REJECTED_OWNER_UNKNOWN
        IntellijSearchScopeFailure.NoReadableSourceRoots -> IntellijReadCounter.SCOPE_REJECTED_NO_READABLE_ROOTS
        IntellijSearchScopeFailure.SourceSetsNotInModel -> IntellijReadCounter.SCOPE_REJECTED_SOURCE_SETS_NOT_IN_MODEL
        IntellijSearchScopeFailure.DirectoryOutsideSourceRoots ->
            IntellijReadCounter.SCOPE_REJECTED_DIRECTORY_OUTSIDE_SOURCE_ROOTS
        IntellijSearchScopeFailure.DirectoryInExcludedSourceRoots ->
            IntellijReadCounter.SCOPE_REJECTED_DIRECTORY_IN_EXCLUDED_SOURCE_ROOTS
        IntellijSearchScopeFailure.DirectoryAbsent -> IntellijReadCounter.SCOPE_REJECTED_DIRECTORY_ABSENT
        is IntellijSearchScopeFailure.SourceRootNotImported ->
            IntellijReadCounter.SCOPE_REJECTED_SOURCE_ROOT_NOT_IMPORTED
    }
