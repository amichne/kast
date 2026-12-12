package io.github.amichne.kast.change.verify

import io.github.amichne.kast.change.contract.AddDeclarationKind
import io.github.amichne.kast.change.contract.ExpectedAddDeclarationDelta
import io.github.amichne.kast.kernel.Refinement

enum class ObservedAddDeclarationDeltaFailure {
    DECLARATION_COUNT_INVALID,
    DECLARATION_MISSING,
    DECLARATION_AMBIGUOUS,
    PACKAGE_NAME_INVALID,
    DECLARATION_NAME_INVALID,
}

/** Detached compiler observation of the declaration added in the resulting generation. */
class ObservedAddDeclarationDelta private constructor(private val identity: ExpectedAddDeclarationDelta) {
    val packageName: String
        get() = identity.packageName

    val declarationName: String
        get() = identity.declarationName

    val declarationKind: AddDeclarationKind
        get() = identity.declarationKind

    companion object {
        /**
         * Proof transition: `(String, String, AddDeclarationKind, Int) -> Refinement< ObservedAddDeclarationDelta,
         * ObservedAddDeclarationDeltaFailure>`.
         *
         * Establishes one unique compiler-projected canonical package and declaration identity.
         * [ObservedAddDeclarationDeltaFailure] is the closed expected failure. Raw compiler names and match count may
         * enter only at the result-generation semantic observation boundary.
         */
        fun fromCompilerBoundary(
            packageName: String,
            declarationName: String,
            declarationKind: AddDeclarationKind,
            matchingDeclarationCount: Int,
        ): Refinement<ObservedAddDeclarationDelta, ObservedAddDeclarationDeltaFailure> =
            when (matchingDeclarationCount) {
                in Int.MIN_VALUE until 0 ->
                    Refinement.Rejected(ObservedAddDeclarationDeltaFailure.DECLARATION_COUNT_INVALID)
                0 -> Refinement.Rejected(ObservedAddDeclarationDeltaFailure.DECLARATION_MISSING)
                1 -> admitObservedDeclaration(packageName, declarationName, declarationKind)
                else -> Refinement.Rejected(ObservedAddDeclarationDeltaFailure.DECLARATION_AMBIGUOUS)
            }

        private fun admitObservedDeclaration(
            packageName: String,
            declarationName: String,
            declarationKind: AddDeclarationKind,
        ): Refinement<ObservedAddDeclarationDelta, ObservedAddDeclarationDeltaFailure> =
            when (
                val admitted =
                    ExpectedAddDeclarationDelta.admit(
                        packageName,
                        declarationName,
                        declarationKind,
                    )
            ) {
                is Refinement.Refined -> Refinement.Refined(ObservedAddDeclarationDelta(admitted.value))
                is Refinement.Rejected ->
                    Refinement.Rejected(
                        when (admitted.failure) {
                            io.github.amichne.kast.change.contract.ExpectedAddDeclarationDeltaFailure
                                .PACKAGE_NAME_INVALID -> ObservedAddDeclarationDeltaFailure.PACKAGE_NAME_INVALID
                            io.github.amichne.kast.change.contract.ExpectedAddDeclarationDeltaFailure
                                .DECLARATION_NAME_INVALID -> ObservedAddDeclarationDeltaFailure.DECLARATION_NAME_INVALID
                        }
                    )
            }
    }
}

enum class AddDeclarationSemanticDeltaFailure {
    PACKAGE_MISMATCH,
    DECLARATION_NAME_MISMATCH,
    DECLARATION_KIND_MISMATCH,
}

/** Exact accepted semantic delta retaining both expected and observed typed identities. */
class AcceptedAddDeclarationSemanticDelta
private constructor(
    val expected: ExpectedAddDeclarationDelta,
    val observed: ObservedAddDeclarationDelta,
) {
    companion object {
        /**
         * Proof transition: `(ExpectedAddDeclarationDelta, ObservedAddDeclarationDelta) ->
         * Refinement<AcceptedAddDeclarationSemanticDelta, AddDeclarationSemanticDeltaFailure>`.
         *
         * Establishes exact package, declaration name, and declaration kind equality.
         * [AddDeclarationSemanticDeltaFailure] is the closed expected failure. No raw extraction is permitted beyond
         * this pure comparator.
         */
        fun compare(
            expected: ExpectedAddDeclarationDelta,
            observed: ObservedAddDeclarationDelta,
        ): Refinement<AcceptedAddDeclarationSemanticDelta, AddDeclarationSemanticDeltaFailure> =
            when {
                observed.packageName != expected.packageName ->
                    Refinement.Rejected(AddDeclarationSemanticDeltaFailure.PACKAGE_MISMATCH)
                observed.declarationName != expected.declarationName ->
                    Refinement.Rejected(AddDeclarationSemanticDeltaFailure.DECLARATION_NAME_MISMATCH)
                observed.declarationKind != expected.declarationKind ->
                    Refinement.Rejected(AddDeclarationSemanticDeltaFailure.DECLARATION_KIND_MISMATCH)
                else -> Refinement.Refined(AcceptedAddDeclarationSemanticDelta(expected, observed))
            }
    }
}
