package io.github.amichne.kast.protocol.contract

import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable

/** Explicit workspace lifecycle effects; semantic reads never select either effect. */
@Serializable
enum class WorkspaceRefreshEffect {
    FILE_REFRESH,
    GRADLE_MODEL_RELOAD,
}

@Serializable
sealed interface WorkspaceRefreshCommand {
    @Serializable
    @SerialName("request")
    data class Request(
        val requestId: String,
        val effect: WorkspaceRefreshEffect,
        val preparationMillis: Long? = WorkspacePreparationBudget.limit.value,
    ) : WorkspaceRefreshCommand

    @Serializable @SerialName("status") data class Status(val requestId: String) : WorkspaceRefreshCommand

    @Serializable
    @SerialName("configure")
    data class Configure(val rule: WorkspaceRefreshRule) : WorkspaceRefreshCommand
}

/** One exact task of the authorized linked build, disabled for every new host. */
@Serializable
sealed interface WorkspaceRefreshRule {
    @Serializable @SerialName("off") data object Off : WorkspaceRefreshRule

    @Serializable
    @SerialName("task_success")
    data class TaskSuccess(val task: String, val effect: WorkspaceRefreshEffect) : WorkspaceRefreshRule
}

@Serializable
sealed interface WorkspaceRefreshResult {
    @Serializable
    @SerialName("pending")
    data class Pending(val requestId: String, val stage: WorkspaceRefreshStage) : WorkspaceRefreshResult

    @Serializable @SerialName("complete") data class Complete(val requestId: String) : WorkspaceRefreshResult

    @Serializable
    @SerialName("failed")
    data class Failed(
        val requestId: String,
        val reason: WorkspaceRefreshFailure,
        @kotlinx.serialization.EncodeDefault(kotlinx.serialization.EncodeDefault.Mode.NEVER)
        val preparation: WorkspacePreparationTiming? = null,
        @kotlinx.serialization.EncodeDefault(kotlinx.serialization.EncodeDefault.Mode.NEVER)
        val gradleImport: GradleImportRejection? = null,
    ) : WorkspaceRefreshResult

    @Serializable
    @SerialName("rejected")
    data class Rejected(
        val reason: WorkspaceRefreshFailure,
        @kotlinx.serialization.EncodeDefault(kotlinx.serialization.EncodeDefault.Mode.NEVER)
        val gradleJvm: GradleJvmRejection? = null,
    ) : WorkspaceRefreshResult

    @Serializable
    @SerialName("configured")
    data class Configured(val rule: WorkspaceRefreshRule) : WorkspaceRefreshResult
}

@Serializable
enum class WorkspaceRefreshStage {
    QUEUED,
    EFFECT,
    ADMISSION,
}

@Serializable
enum class WorkspaceRefreshFailure {
    MODEL_RELOAD_REQUIRED,
    INVALID_REQUEST,
    UNLINKED_BUILD,
    UNSAVED_DOCUMENTS,
    DISPOSED,
    CAPACITY,
    UNKNOWN_REQUEST,
    REQUEST_CONFLICT,
    EFFECT_FAILED,
    /** No Gradle version could be derived from the workspace wrapper before the initial link. */
    GRADLE_DISTRIBUTION_UNAVAILABLE,
    /** No admissible JVM could be selected or registered for the workspace Gradle version. */
    GRADLE_JVM_UNAVAILABLE,
    CANCELLED,
    DEADLINE_EXCEEDED,
    ADMISSION_REJECTED,
    NEWER_CHANGE,
}

@Serializable
data class WorkspaceRefreshResponse(
    val root: String,
    val host: String,
    val result: WorkspaceRefreshResult,
)

@Serializable
data class WorkspaceRefreshTransportRequest(
    val root: String,
    val document: String,
    val type: String = "WORKSPACE_REFRESH",
)
