package io.github.amichne.kast.coordinator.protocol

import io.github.amichne.kast.kernel.Refinement
import java.util.UUID

@JvmInline
internal value class BindingInstallationId private constructor(val value: String) {
    companion object {
        internal fun admit(raw: String): BindingInstallationId? =
            raw.takeIf { it.matches(Regex("[A-Za-z0-9._:-]{1,256}")) }?.let(::BindingInstallationId)
    }
}

@JvmInline
internal value class BindingStateEpoch private constructor(val value: UUID) {
    companion object {
        internal fun admit(raw: String): BindingStateEpoch? =
            try {
                UUID.fromString(raw).takeIf { it.toString() == raw }?.let(::BindingStateEpoch)
            } catch (_: IllegalArgumentException) {
                null
            }
    }
}

internal enum class ThreadBindingOwnerFailure {
    INSTALLATION_REJECTED,
    EPOCH_REJECTED,
}

internal sealed interface ThreadBindingOwner {
    data object ProtocolFixture : ThreadBindingOwner

    data class Installation(val installationId: BindingInstallationId, val stateEpoch: BindingStateEpoch) :
        ThreadBindingOwner

    companion object {
        internal fun admit(
            installationId: String,
            stateEpoch: String,
        ): Refinement<Installation, ThreadBindingOwnerFailure> {
            val installation =
                BindingInstallationId.admit(installationId)
                    ?: return Refinement.Rejected(ThreadBindingOwnerFailure.INSTALLATION_REJECTED)
            val epoch =
                BindingStateEpoch.admit(stateEpoch)
                    ?: return Refinement.Rejected(ThreadBindingOwnerFailure.EPOCH_REJECTED)
            return Refinement.Refined(Installation(installation, epoch))
        }
    }
}
