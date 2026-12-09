package io.github.amichne.kast.relation.contract

import io.github.amichne.kast.kernel.Refinement
import io.github.amichne.kast.symbol.contract.CompilerDeclarationAddress

enum class RelationOwnershipUnavailableCause {
    UNSUPPORTED_DECLARATION,
    UNRESOLVED_DECLARATION,
    /** A local declaration owns the occurrence, but no non-local declaration that contains it was proven. */
    ENCLOSING_DECLARATION_UNAVAILABLE,
}

enum class RelationReferenceOwnershipFailure {
    /** A local declaration has no qualified identity; it owns an occurrence only beside its enclosing declaration. */
    LOCAL_DECLARATION,
    /** Only a local declaration needs an enclosing declaration. */
    NON_LOCAL_DECLARATION,
    /** The enclosing declaration must itself be non-local. */
    LOCAL_ENCLOSING_DECLARATION,
    /** The enclosing declaration must contain the local declaration in the same file. */
    ENCLOSING_DECLARATION_DOES_NOT_CONTAIN,
}

sealed interface RelationReferenceOwnership {
    /** A non-local declaration owns the occurrence; its compiler address is qualified. */
    @ConsistentCopyVisibility
    data class DeclarationOwned private constructor(val declaration: RelationEndpoint.Resolved) :
        RelationReferenceOwnership {
        companion object {
            /**
             * Proof transition: `RelationEndpoint.Resolved -> DeclarationOwned`.
             *
             * Admits only a declaration with a qualified compiler address. A local owner must use
             * [LocalDeclarationOwned], so no consumer reads a local declaration as a qualified owner.
             */
            fun of(
                declaration: RelationEndpoint.Resolved
            ): Refinement<DeclarationOwned, RelationReferenceOwnershipFailure> =
                when (declaration.signature.declarationAddress) {
                    is CompilerDeclarationAddress.Qualified -> Refinement.Refined(DeclarationOwned(declaration))
                    is CompilerDeclarationAddress.Local ->
                        Refinement.Rejected(RelationReferenceOwnershipFailure.LOCAL_DECLARATION)
                }
        }
    }

    /**
     * A local declaration owns the occurrence. [local] is that exact owner, which has no qualified identity;
     * [enclosing] is the nearest non-local declaration that contains it in the same file.
     */
    @ConsistentCopyVisibility
    data class LocalDeclarationOwned
    private constructor(
        val local: RelationEndpoint.Resolved,
        val enclosing: RelationEndpoint.Resolved,
    ) : RelationReferenceOwnership {
        companion object {
            /** Proof transition: `(local, enclosing) -> LocalDeclarationOwned`. */
            fun of(
                local: RelationEndpoint.Resolved,
                enclosing: RelationEndpoint.Resolved,
            ): Refinement<LocalDeclarationOwned, RelationReferenceOwnershipFailure> =
                when {
                    local.signature.declarationAddress !is CompilerDeclarationAddress.Local ->
                        Refinement.Rejected(RelationReferenceOwnershipFailure.NON_LOCAL_DECLARATION)
                    enclosing.signature.declarationAddress !is CompilerDeclarationAddress.Qualified ->
                        Refinement.Rejected(RelationReferenceOwnershipFailure.LOCAL_ENCLOSING_DECLARATION)
                    enclosing.file != local.file ||
                        enclosing.range.startInclusive > local.range.startInclusive ||
                        enclosing.range.endExclusive < local.range.endExclusive ||
                        enclosing.range == local.range ->
                        Refinement.Rejected(RelationReferenceOwnershipFailure.ENCLOSING_DECLARATION_DOES_NOT_CONTAIN)
                    else -> Refinement.Refined(LocalDeclarationOwned(local, enclosing))
                }
        }
    }

    data class FileScoped(val context: RelationReferenceContext) : RelationReferenceOwnership

    data class Unavailable(val cause: RelationOwnershipUnavailableCause) : RelationReferenceOwnership
}
