package io.github.amichne.kast.symbol.intellij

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

    /** The directory restriction meets none of the scope's readable source roots; emptiness would be vacuous. */
    data object DirectoryOutsideSourceRoots : IntellijSearchScopeFailure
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
    }
