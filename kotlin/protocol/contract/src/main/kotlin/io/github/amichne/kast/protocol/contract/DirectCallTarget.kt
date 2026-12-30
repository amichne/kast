package io.github.amichne.kast.protocol.contract

import io.github.amichne.kast.kernel.Refinement
import io.github.amichne.kast.symbol.contract.DeclarationKey
import io.github.amichne.kast.symbol.contract.DirectCallGap
import io.github.amichne.kast.symbol.contract.DirectCallSearch

/** Why Kast cannot prove that no source calls the declaration of a key. */
sealed interface DirectCallTargetFailure {
    data class InvalidKey(val reason: DeclarationKeyDocumentFailure) : DirectCallTargetFailure

    /** Source does not call a class, a property or a type alias. It calls a constructor or a function. */
    data object NotAFunction : DirectCallTargetFailure

    /** Kotlin and Java call the function under two names, and a key has one of them. */
    data object MappedType : DirectCallTargetFailure

    /** An enum constant without arguments calls the constructor, but the search for references does not find it. */
    data object Constructor : DirectCallTargetFailure

    /** A string template and `+` call `toString()`, but the search for references does not find them. */
    data object StringConversion : DirectCallTargetFailure

    /** A data class calls `equals` and `hashCode` of each property, but no source contains these calls. */
    data object Equality : DirectCallTargetFailure
}

/** The key of one function whose every direct call in source is a reference that Kast finds. */
@JvmInline
value class DirectCallTarget private constructor(val key: DeclarationKeyDocument) {
    companion object {
        fun parse(raw: String): Refinement<DirectCallTarget, DirectCallTargetFailure> =
            when (val key = DeclarationKey.parse(raw)) {
                is Refinement.Refined ->
                    when (val search = DirectCallSearch.of(key.value)) {
                        DirectCallSearch.FindsEachCall ->
                            Refinement.Refined(DirectCallTarget(DeclarationKeyDocument.from(key.value)))
                        is DirectCallSearch.CanMissCalls -> Refinement.Rejected(search.gap.failure())
                    }
                is Refinement.Rejected ->
                    Refinement.Rejected(DirectCallTargetFailure.InvalidKey(key.failure.document()))
            }
    }
}

private fun DirectCallGap.failure(): DirectCallTargetFailure =
    when (this) {
        DirectCallGap.NOT_A_FUNCTION -> DirectCallTargetFailure.NotAFunction
        DirectCallGap.MAPPED_TYPE -> DirectCallTargetFailure.MappedType
        DirectCallGap.CONSTRUCTOR -> DirectCallTargetFailure.Constructor
        DirectCallGap.STRING_CONVERSION -> DirectCallTargetFailure.StringConversion
        DirectCallGap.EQUALITY -> DirectCallTargetFailure.Equality
    }
