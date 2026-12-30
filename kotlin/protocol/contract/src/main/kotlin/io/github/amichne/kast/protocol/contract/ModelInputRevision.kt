package io.github.amichne.kast.protocol.contract

import io.github.amichne.kast.kernel.Refinement
import kotlinx.serialization.Serializable

enum class ModelInputRevisionFailure {
    NEGATIVE
}

/**
 * How many changes of the Gradle model inputs one Host project had seen. A request that needs a new model gets this
 * number. Its repeat names the number again, so that a change which came later belongs to a later request.
 */
@JvmInline
@Serializable
value class ModelInputRevision private constructor(val value: Long) {
    companion object {
        fun parse(value: Long): Refinement<ModelInputRevision, ModelInputRevisionFailure> =
            if (value >= 0) Refinement.Refined(ModelInputRevision(value))
            else Refinement.Rejected(ModelInputRevisionFailure.NEGATIVE)
    }
}
