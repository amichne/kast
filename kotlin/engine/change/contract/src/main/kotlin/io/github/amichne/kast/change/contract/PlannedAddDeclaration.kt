package io.github.amichne.kast.change.contract

import io.github.amichne.kast.kernel.Refinement
import kotlinx.serialization.Serializable

@Serializable
@JvmInline
value class ChangePlanId private constructor(val value: String) {
    companion object {
        /**
         * Proof transition: `String -> Refinement<ChangePlanId, ChangePlanIdFailure>`.
         *
         * Establishes an opaque canonical lowercase SHA-256 plan identity. The closed expected failure is
         * `ChangePlanIdFailure.INVALID`; raw extraction is permitted only at transport and durable-journal boundaries.
         */
        fun parse(raw: String): Refinement<ChangePlanId, ChangePlanIdFailure> =
            if (Regex("[0-9a-f]{64}").matches(raw)) {
                Refinement.Refined(ChangePlanId(raw))
            } else {
                Refinement.Rejected(ChangePlanIdFailure.INVALID)
            }

        internal fun fromCanonicalIdentity(value: String): ChangePlanId = ChangePlanId(sha256Hex(value.toByteArray()))
    }
}

enum class ChangePlanIdFailure {
    INVALID
}

typealias AddDeclarationPlanId = ChangePlanId
