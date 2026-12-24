package io.github.amichne.kast.change.contract

import io.github.amichne.kast.kernel.Refinement
import kotlinx.serialization.Serializable

@Serializable
enum class AddDeclarationKind {
    CLASS,
    INTERFACE,
    OBJECT,
    ENUM_CLASS,
    ANNOTATION_CLASS,
    FUNCTION,
    PROPERTY,
    TYPE_ALIAS,
}

enum class ExpectedAddDeclarationDeltaFailure {
    PACKAGE_NAME_INVALID,
    DECLARATION_NAME_INVALID,
}

@Serializable
@ConsistentCopyVisibility
data class ExpectedAddDeclarationDelta
private constructor(
    val packageName: String,
    val declarationName: String,
    val declarationKind: AddDeclarationKind,
) {
    companion object {
        /**
         * Proof transition: Raw semantic fields to Refinement of ExpectedAddDeclarationDelta or
         * ExpectedAddDeclarationDeltaFailure.
         *
         * Establishes the exact operation-specific declaration identity expected after apply.
         * ExpectedAddDeclarationDeltaFailure is the closed expected failure. Raw semantic strings may be extracted only
         * by the compiler-backed planning adapter.
         */
        fun admit(
            packageName: String,
            declarationName: String,
            declarationKind: AddDeclarationKind,
        ): Refinement<ExpectedAddDeclarationDelta, ExpectedAddDeclarationDeltaFailure> {
            if (!validPackageName(packageName)) {
                return Refinement.Rejected(ExpectedAddDeclarationDeltaFailure.PACKAGE_NAME_INVALID)
            }
            if (!canonicalName(declarationName)) {
                return Refinement.Rejected(ExpectedAddDeclarationDeltaFailure.DECLARATION_NAME_INVALID)
            }
            return Refinement.Refined(
                ExpectedAddDeclarationDelta(
                    packageName = packageName,
                    declarationName = declarationName,
                    declarationKind = declarationKind,
                )
            )
        }
    }
}

@Serializable
enum class AddDeclarationObligation {
    TARGET_PREIMAGE_UNCHANGED,
    GENERATION_UNCHANGED,
    OWNER_AND_PROVENANCE_UNCHANGED,
    DECLARED_WRITE_SET_CLOSED,
    EXPECTED_POSTIMAGE_OBSERVED,
    DECLARATION_IDENTITY_OBSERVED,
    COMPILER_COLLISION_REMAINS_ABSENT,

    /**
     * No reference from code that existed before the edit resolves to the declaration that the edit added, and the edit
     * is of a kind that can change such a reference in no other way. A live receipt states the scope of the comparison
     * that proves this. A receipt that records no comparison carries the name only.
     */
    OUTBOUND_BINDINGS_PRESERVED,

    /** As [OUTBOUND_BINDINGS_PRESERVED], for each reference to a declaration that existed before the edit. */
    EXISTING_BINDINGS_PRESERVED,
    COMPILER_DIAGNOSTICS_CLEAR,
    RESULT_GENERATION_PUBLISHED,
}

private fun canonicalName(raw: String): Boolean = raw.isNotBlank() && raw == raw.trim() && raw.none(Char::isISOControl)

private fun validPackageName(raw: String): Boolean = raw.isEmpty() || raw.split('.').all(::canonicalName)
