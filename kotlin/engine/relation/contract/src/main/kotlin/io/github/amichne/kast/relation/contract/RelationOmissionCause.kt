package io.github.amichne.kast.relation.contract

/**
 * A construct that by itself makes an omission's reason hold for the read. It names why the provider cannot prove
 * completion; samples separately locate the omitted items. A cause never confers relation authority.
 */
sealed interface RelationOmissionCause {
    /** The provider named no construct beyond the reason. */
    data object Unattributed : RelationOmissionCause

    /** Native reference search cannot prove that no convention use of the subject remains. */
    data class ConventionSearch(val gap: ConventionSearchGap) : RelationOmissionCause
}

/** Whether [this] cause can explain [reason]. A convention gap leaves only the provider incomplete. */
internal fun RelationOmissionCause.explains(reason: RelationLimitation): Boolean =
    when (this) {
        RelationOmissionCause.Unattributed -> true
        is RelationOmissionCause.ConventionSearch -> reason == RelationLimitation.PROVIDER_INCOMPLETE
    }

/** The rule that kept exhausted native reference search from proving every convention use of one subject. */
sealed interface ConventionSearchGap {
    /** Native search has no provider for the syntax that calls this role, such as a `for` loop step. */
    data class NoProvider(val role: UnsearchableConventionRole) : ConventionSearchGap

    /** Native search misses the convention uses of a compiled declaration. */
    data object CompiledDeclaration : ConventionSearchGap

    /**
     * Native search follows inferred types, and that route stops at a value from this source declaration. The link can
     * produce the subject's receiver. [location] is the link's name, when the file has a detached identity.
     */
    data class TypeLink(val role: ConventionTypeLinkRole, val location: RelationOmissionSample) : ConventionSearchGap
}

/** Convention roles whose call syntax has no native reference provider. */
enum class UnsearchableConventionRole {
    /** The indexed write in a compound assignment, `a[i] += x`. */
    SET,
    HAS_NEXT,
    NEXT,
    GET_VALUE,
    SET_VALUE,
}

/** Convention roles whose result type native search does not follow to a later convention call. */
enum class ConventionTypeLinkRole {
    ITERATOR,
    NEXT,
    GET_VALUE,
}
