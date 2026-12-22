package io.github.amichne.kast.distribution.cli

import kotlinx.serialization.Required
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable

@Serializable
internal enum class UninstallArtifact {
    USER_STATE
}

/** Bounded cleanup evidence names only owned artifact categories, never configuration contents. */
@Serializable
internal sealed interface UninstallCleanupObservation {
    val artifact: UninstallArtifact

    @Serializable
    @SerialName("STARTED")
    data class Started(override val artifact: UninstallArtifact) : UninstallCleanupObservation

    @Serializable
    @SerialName("COMPLETED")
    data class Completed(override val artifact: UninstallArtifact) : UninstallCleanupObservation

    @Serializable
    @SerialName("USER_STATE_REJECTED")
    data class UserStateRejected(val failure: UserStateCleanupFailure) : UninstallCleanupObservation {
        @Required override val artifact: UninstallArtifact = UninstallArtifact.USER_STATE
    }
}
