package io.github.amichne.kast.relation.intellij

import io.github.amichne.kast.relation.contract.RelationCompilerRejection
import io.github.amichne.kast.workspace.contract.WorkspaceSearchScopeModelFailure
import io.github.amichne.kast.workspace.intellij.read.IntellijReadCounter

/** Closed reasons a relation scope cannot compile; each one reaches read diagnostics through [counter]. */
internal sealed interface IntellijRelationScopeFailure {
    @ConsistentCopyVisibility
    data class ProjectModelRejected internal constructor(val failures: Set<WorkspaceSearchScopeModelFailure>) :
        IntellijRelationScopeFailure

    data object LeaseRootMismatch : IntellijRelationScopeFailure

    data object OwnerNotInModel : IntellijRelationScopeFailure

    data object TargetProvenanceUnknown : IntellijRelationScopeFailure

    data object TargetOwnershipAmbiguous : IntellijRelationScopeFailure

    data object NoReadableSourceRoots : IntellijRelationScopeFailure

    /** An exact source-set selection names no source set the complete model owns; emptiness would be vacuous. */
    data object SourceSetsNotInModel : IntellijRelationScopeFailure

    /** The directory restriction meets none of the scope's readable source roots; emptiness would be vacuous. */
    data object DirectoryOutsideSourceRoots : IntellijRelationScopeFailure

    /** The directory restriction names a path that does not exist. Emptiness would be vacuous. */
    data object DirectoryAbsent : IntellijRelationScopeFailure
}

internal fun IntellijRelationScopeFailure.counter(): IntellijReadCounter =
    when (this) {
        is IntellijRelationScopeFailure.ProjectModelRejected,
        IntellijRelationScopeFailure.LeaseRootMismatch -> IntellijReadCounter.SCOPE_REJECTED_MODEL_UNAVAILABLE
        IntellijRelationScopeFailure.OwnerNotInModel,
        IntellijRelationScopeFailure.TargetProvenanceUnknown,
        IntellijRelationScopeFailure.TargetOwnershipAmbiguous -> IntellijReadCounter.SCOPE_REJECTED_OWNER_UNKNOWN
        IntellijRelationScopeFailure.NoReadableSourceRoots -> IntellijReadCounter.SCOPE_REJECTED_NO_READABLE_ROOTS
        IntellijRelationScopeFailure.SourceSetsNotInModel -> IntellijReadCounter.SCOPE_REJECTED_SOURCE_SETS_NOT_IN_MODEL
        IntellijRelationScopeFailure.DirectoryOutsideSourceRoots ->
            IntellijReadCounter.SCOPE_REJECTED_DIRECTORY_OUTSIDE_SOURCE_ROOTS
        IntellijRelationScopeFailure.DirectoryAbsent -> IntellijReadCounter.SCOPE_REJECTED_DIRECTORY_ABSENT
    }

internal sealed interface IntellijRelationScopeCompilation {
    data class Compiled(val scope: CompiledRelationScope) : IntellijRelationScopeCompilation

    data class Rejected(val failures: Set<IntellijRelationScopeFailure>) : IntellijRelationScopeCompilation {
        /** A caller can correct a scope that selects no source, so that cause stays distinct from other rejections. */
        fun rejection(): RelationCompilerRejection =
            when {
                IntellijRelationScopeFailure.SourceSetsNotInModel in failures ->
                    RelationCompilerRejection.SCOPE_SOURCE_SET_NOT_IN_MODEL
                IntellijRelationScopeFailure.DirectoryAbsent in failures ->
                    RelationCompilerRejection.SCOPE_DIRECTORY_ABSENT
                IntellijRelationScopeFailure.DirectoryOutsideSourceRoots in failures ->
                    RelationCompilerRejection.SCOPE_DIRECTORY_OUTSIDE_SOURCE_ROOTS
                else -> RelationCompilerRejection.SCOPE_REJECTED
            }
    }
}
