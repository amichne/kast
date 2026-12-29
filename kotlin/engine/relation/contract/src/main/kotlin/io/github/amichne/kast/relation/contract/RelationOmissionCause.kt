package io.github.amichne.kast.relation.contract

import io.github.amichne.kast.workspace.contract.LibraryName
import io.github.amichne.kast.workspace.contract.WorkspaceModuleIdentity

/**
 * A construct that by itself makes an omission's reason hold for the read. It names why the provider cannot prove
 * completion; samples separately locate the omitted items. A cause never confers relation authority.
 */
sealed interface RelationOmissionCause {
    /** The provider named no construct beyond the reason. */
    data object Unattributed : RelationOmissionCause

    /** Native reference search cannot prove that no convention use of the subject remains. */
    data class ConventionSearch(val gap: ConventionSearchGap) : RelationOmissionCause

    /**
     * The compiler of [module] reads the archive [library], and the provider cannot. A call there can name any library
     * declaration without a sign of it.
     */
    data class UnreadableLibrary(val module: WorkspaceModuleIdentity, val library: LibraryName) : RelationOmissionCause
}

/** Whether [this] cause can explain [reason]. Each named construct leaves only the provider incomplete. */
internal fun RelationOmissionCause.explains(reason: RelationLimitation): Boolean =
    when (this) {
        RelationOmissionCause.Unattributed -> true
        is RelationOmissionCause.ConventionSearch,
        is RelationOmissionCause.UnreadableLibrary -> reason == RelationLimitation.PROVIDER_INCOMPLETE
    }

/** The rule that kept exhausted native reference search from proving every convention use of one subject. */
sealed interface ConventionSearchGap {
    /** Native search misses the convention uses of a compiled declaration. */
    data object CompiledDeclaration : ConventionSearchGap
}
