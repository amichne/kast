package io.github.amichne.kast.coordinator.runtime

import io.github.amichne.kast.coordinator.ide.HostIncarnationFailure
import io.github.amichne.kast.protocol.contract.GradleImportRejection
import io.github.amichne.kast.protocol.contract.GradleJvmRejection
import io.github.amichne.kast.protocol.contract.IdeLifecycleFailure
import io.github.amichne.kast.protocol.contract.WorkspaceInspectionReadinessReason
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable

@Serializable
sealed interface WorkspaceDemandCause {
    @Serializable
    @SerialName("preparation")
    data class Preparation(
        val failure: WorkspacePreparationFailure,
        /** What the Host last waited for when the time of the preparation ended. */
        @kotlinx.serialization.EncodeDefault(kotlinx.serialization.EncodeDefault.Mode.NEVER)
        val waitingFor: WorkspaceInspectionReadinessReason? = null,
    ) : WorkspaceDemandCause

    @Serializable
    @SerialName("lifecycle")
    data class Lifecycle(
        val reason: IdeLifecycleFailure,
        @kotlinx.serialization.EncodeDefault(kotlinx.serialization.EncodeDefault.Mode.NEVER)
        val gradleJvm: GradleJvmRejection? = null,
        @kotlinx.serialization.EncodeDefault(kotlinx.serialization.EncodeDefault.Mode.NEVER)
        val gradleImport: GradleImportRejection? = null,
        /** What the preparation last waited for. */
        @kotlinx.serialization.EncodeDefault(kotlinx.serialization.EncodeDefault.Mode.NEVER)
        val waitingFor: WorkspaceInspectionReadinessReason? = null,
    ) : WorkspaceDemandCause

    @Serializable @SerialName("host_changed") data object HostChanged : WorkspaceDemandCause

    @Serializable
    @SerialName("host_incarnation")
    data class HostIncarnation(val reason: HostIncarnationFailure) : WorkspaceDemandCause
}
