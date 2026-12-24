package io.github.amichne.kast.distribution.cli

import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable

@Serializable
internal enum class LifecycleOperation {
    STOP_FORCE
}

@Serializable
internal enum class LifecycleStage {
    FENCE,
    COORDINATOR,
}

@Serializable
internal enum class LifecycleFailure {
    OWNERSHIP_UNPROVEN,
    FENCE_REJECTED,
    CHILD_REJECTED,
    CHILD_DEADLINE_EXCEEDED,
    FILESYSTEM_REJECTED,
}

@Serializable
internal sealed interface LifecycleObservation {
    val operation: LifecycleOperation
    val stage: LifecycleStage
    val component: String

    @Serializable
    @SerialName("STARTED")
    data class Started(
        override val operation: LifecycleOperation,
        override val stage: LifecycleStage,
        override val component: String = "kast-lifecycle",
    ) : LifecycleObservation

    @Serializable
    @SerialName("COMPLETED")
    data class Completed(
        override val operation: LifecycleOperation,
        override val stage: LifecycleStage,
        override val component: String = "kast-lifecycle",
    ) : LifecycleObservation

    @Serializable
    @SerialName("REJECTED")
    data class Rejected(
        override val operation: LifecycleOperation,
        override val stage: LifecycleStage,
        val failure: LifecycleFailure,
        override val component: String = "kast-lifecycle",
    ) : LifecycleObservation

    companion object {
        fun started(operation: LifecycleOperation, stage: LifecycleStage): LifecycleObservation =
            Started(operation, stage)

        fun completed(operation: LifecycleOperation, stage: LifecycleStage): LifecycleObservation =
            Completed(operation, stage)

        fun rejected(
            operation: LifecycleOperation,
            stage: LifecycleStage,
            failure: LifecycleFailure,
        ): LifecycleObservation = Rejected(operation, stage, failure)
    }
}

internal sealed interface LifecycleEffect {
    data object Completed : LifecycleEffect

    /** [reported] is the child's own failure code, when a service child reported one. */
    data class Rejected(val failure: LifecycleFailure, val reported: ServiceFailureCode? = null) : LifecycleEffect
}

internal sealed interface LifecycleChildObservation {
    /** [reported] is the failure document a service child wrote before a non-zero exit, when it wrote one. */
    data class Exited(val code: Int, val reported: ServiceRejection? = null) : LifecycleChildObservation

    data object DeadlineExceeded : LifecycleChildObservation

    data object Unavailable : LifecycleChildObservation
}

internal fun interface LifecycleChildExecutor {
    fun execute(
        command: List<String>,
        directory: java.nio.file.Path,
        environment: Map<String, String>,
    ): LifecycleChildObservation
}
