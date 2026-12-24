package io.github.amichne.kast.coordinator

import io.github.amichne.kast.kernel.Refinement

internal const val COORDINATOR_VERSION = "0.7.0"

@JvmInline
internal value class CoordinatorServiceIdentity private constructor(val value: String) {
    companion object {
        internal fun admit(raw: String): CoordinatorServiceIdentity? =
            raw.takeIf(IDENTITY::matches)?.let(::CoordinatorServiceIdentity)

        private val IDENTITY = Regex("sha256:[0-9a-f]{64}")
    }
}

/** The platform supervisor that starts the semantic coordinator. */
internal fun interface PersistentCoordinatorServiceHost {
    fun submitSemantic(command: SemanticServiceLaunch): Refinement<Unit, PersistentCoordinatorServiceFailure>
}
