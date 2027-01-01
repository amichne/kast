package io.github.amichne.kast.workspace.intellij.read.hosted

import io.github.amichne.kast.workspace.contract.LiveSemanticReadFailure
import io.github.amichne.kast.workspace.contract.ProjectReadEpochObservationFailure
import io.github.amichne.kast.workspace.contract.VfsPassiveReadAdmissionFailure
import io.github.amichne.kast.workspace.contract.VfsPassiveReadUnavailableCause
import io.github.amichne.kast.workspace.intellij.read.ExistingProjectAdmissionFailure
import kotlinx.serialization.ExperimentalSerializationApi
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.JsonClassDiscriminator

/** Guidance is conditional on a new observation; no retry deadline or active import is inferred. */
@OptIn(ExperimentalSerializationApi::class)
@Serializable
@JsonClassDiscriminator("kind")
sealed interface HostedReadRecovery {
    @Serializable
    @SerialName("increase_host_deadline")
    class IncreaseHostDeadline private constructor() : HostedReadRecovery {
        companion object {
            val Required = IncreaseHostDeadline()
        }

        @kotlinx.serialization.EncodeDefault
        val instruction: String =
            "The host deadline expired before semantic work started. Read admission, queue wait, project admission, or cached Gradle model capture consumed the allowance. Inspect the kast_semantic_read stages before you change the query scope. Increase the host query, connection, and client exchange deadlines together if this project needs more preparation time."
    }

    @Serializable
    @SerialName("increase_caller_timeout")
    class IncreaseCallerTimeout private constructor() : HostedReadRecovery {
        companion object {
            val Required = IncreaseCallerTimeout()
        }

        @kotlinx.serialization.EncodeDefault
        val instruction: String =
            "The explicitly requested max_elapsed_ms expired, including admission, indexing waits, and model capture. Increase or omit execution_budget.max_elapsed_ms for a new RUN. Host deadline settings do not extend this caller timeout."
    }

    @Serializable
    @SerialName("after_state_change")
    class GradleModel private constructor() : HostedReadRecovery {
        companion object {
            val Required = GradleModel()
        }

        val check: HostedReadinessCheck = HostedReadinessCheck.IDE_STATUS
        val required: HostedReadinessRequirement = HostedReadinessRequirement.CACHED_GRADLE_MODEL_COMPLETE
        val remediation: HostedReadinessRemediation = HostedReadinessRemediation.OBSERVE_IDE_GRADLE_MODEL
    }

    @Serializable
    @SerialName("after_indexing")
    class Indexing private constructor() : HostedReadRecovery {
        companion object {
            val Required = Indexing()
        }

        val check: HostedReadinessCheck = HostedReadinessCheck.IDE_STATUS
        val required: HostedReadinessRequirement = HostedReadinessRequirement.SMART_MODE
        val remediation: HostedReadinessRemediation = HostedReadinessRemediation.WAIT_FOR_IDE_INDEXING
    }

    @Serializable
    @SerialName("reduce_read_work")
    class ReduceReadWork private constructor() : HostedReadRecovery {
        companion object {
            val Required = ReduceReadWork()
        }

        @kotlinx.serialization.EncodeDefault
        val instruction: String =
            "The hosted read exhausted its time allowance before publishing a validated result. Narrow the file, directory, source-set or traversal scope. Inspect execution_budget for caller limits and host clamps before increasing max_elapsed_ms."
    }

    @Serializable
    @SerialName("cancelled")
    class Cancelled private constructor() : HostedReadRecovery {
        companion object {
            val Required = Cancelled()
        }

        @kotlinx.serialization.EncodeDefault
        val instruction: String =
            "The read was cancelled. Start a new read only if the result is still needed; cancellation does not prove budget exhaustion."
    }

    @Serializable
    @SerialName("save_source")
    class SaveSource private constructor() : HostedReadRecovery {
        companion object {
            val Required = SaveSource()
        }

        @kotlinx.serialization.EncodeDefault
        val instruction: String =
            "Save the affected documents and allow IDE document-to-PSI synchronization, then start a new read."
    }

    @Serializable
    @SerialName("wait_for_capacity")
    class WaitForCapacity private constructor() : HostedReadRecovery {
        companion object {
            val Required = WaitForCapacity()
        }

        @kotlinx.serialization.EncodeDefault
        val instruction: String =
            "Every reader or the read queue was in use. This request did not start semantic work. Allow an active read to finish before you submit another request."
    }

    @Serializable
    @SerialName("restart_read")
    class RestartRead private constructor() : HostedReadRecovery {
        companion object {
            val Required = RestartRead()
        }

        @kotlinx.serialization.EncodeDefault
        val instruction: String =
            "The model or source changed during the read. Start a fresh read; a continuation from the old epoch cannot establish current evidence."
    }

    @Serializable @SerialName("review_failure") data object ReviewFailure : HostedReadRecovery

    @Serializable
    @SerialName("retained_state_unavailable")
    class RetainedStateUnavailable private constructor() : HostedReadRecovery {
        companion object {
            val Required = RetainedStateUnavailable()
        }

        @kotlinx.serialization.EncodeDefault
        val instruction: String =
            "The retained semantic execution state is no longer usable. Start a fresh read; this result did not publish a successor."
    }

    @Serializable
    @SerialName("reduce_retained_work")
    class ReduceRetainedWork private constructor() : HostedReadRecovery {
        companion object {
            val Required = ReduceRetainedWork()
        }

        @kotlinx.serialization.EncodeDefault
        val instruction: String =
            "The host could not retain this page and its unfinished work within the declared capacity. Inspect the retention limits and reduce the retained work before starting a fresh read."
    }
}

@Serializable
enum class HostedReadinessCheck {
    IDE_STATUS
}

@Serializable
enum class HostedReadinessRequirement {
    CACHED_GRADLE_MODEL_COMPLETE,
    SMART_MODE,
}

@Serializable
enum class HostedReadinessRemediation {
    OBSERVE_IDE_GRADLE_MODEL,
    WAIT_FOR_IDE_INDEXING,
}

internal fun HostedQueryFailure.recovery(): HostedReadRecovery =
    when (this) {
        is HostedQueryFailure.Publication -> specificRecovery()
        is HostedQueryFailure.ProjectAdmission -> specificRecovery()
        is HostedQueryFailure.ReadEpoch -> specificRecovery()
        is HostedQueryFailure.Freshness -> specificRecovery()
        is HostedQueryFailure.LiveAuthority ->
            when (cause) {
                LiveSemanticReadFailure.EPOCH_MOVED -> HostedReadRecovery.RestartRead.Required
                LiveSemanticReadFailure.WRONG_ROOT,
                LiveSemanticReadFailure.WRONG_HOST,
                LiveSemanticReadFailure.INCOMPARABLE_EPOCH,
                LiveSemanticReadFailure.EPOCH_EXHAUSTED,
                LiveSemanticReadFailure.REFERENCE_VERSION_UNSUPPORTED,
                LiveSemanticReadFailure.RETIRED -> HostedReadRecovery.ReviewFailure
            }
        HostedQueryFailure.BUDGET_EXCEEDED -> HostedReadRecovery.ReduceReadWork.Required
        HostedQueryFailure.CALLER_TIMEOUT -> HostedReadRecovery.IncreaseCallerTimeout.Required
        HostedQueryFailure.CANCELLED -> HostedReadRecovery.Cancelled.Required
        HostedQueryFailure.DIRTY_DOCUMENTS,
        HostedQueryFailure.UNCOMMITTED_DOCUMENTS -> HostedReadRecovery.SaveSource.Required
        HostedQueryFailure.BUSY,
        is HostedQueryFailure.ReaderWaitExpired -> HostedReadRecovery.WaitForCapacity.Required
        HostedQueryFailure.STALE_REQUEST,
        HostedQueryFailure.MODEL_MOVED,
        HostedQueryFailure.READ_PREEMPTED -> HostedReadRecovery.RestartRead.Required
        HostedQueryFailure.INDEXING -> HostedReadRecovery.Indexing.Required
        is HostedQueryFailure.Configuration,
        HostedQueryFailure.RETIRED,
        HostedQueryFailure.WRONG_ENDPOINT,
        HostedQueryFailure.WRONG_PROJECT,
        HostedQueryFailure.PROJECT_UNAVAILABLE,
        HostedQueryFailure.WRONG_THREAD,
        HostedQueryFailure.RESULT_LIMIT_EXCEEDED,
        is HostedQueryFailure.Platform,
        is HostedQueryFailure.NamedSourceScope -> HostedReadRecovery.ReviewFailure
    }

internal fun HostedQueryFailure.recovery(stage: HostedQueryStage): HostedReadRecovery =
    if (this == HostedQueryFailure.BUDGET_EXCEEDED && stage.ordinal <= HostedQueryStage.MODEL_CAPTURE.ordinal)
        HostedReadRecovery.IncreaseHostDeadline.Required
    else recovery()

private fun HostedQueryFailure.Publication.specificRecovery(): HostedReadRecovery =
    when (cause) {
        HostedPublicationFailureCause.EXPIRED,
        HostedPublicationFailureCause.DEPENDENCY_UNAVAILABLE -> HostedReadRecovery.RetainedStateUnavailable.Required
        HostedPublicationFailureCause.CAPACITY_EXCEEDED -> HostedReadRecovery.ReduceRetainedWork.Required
        HostedPublicationFailureCause.OWNER_RETIRED,
        HostedPublicationFailureCause.CLAIM_UNAVAILABLE,
        HostedPublicationFailureCause.PUBLISHED_PAGE_MISMATCH,
        HostedPublicationFailureCause.NON_ADVANCING_SUCCESSOR,
        HostedPublicationFailureCause.INVALID_FITTED_PAGE -> HostedReadRecovery.ReviewFailure
    }

private fun HostedQueryFailure.ProjectAdmission.specificRecovery(): HostedReadRecovery =
    when (cause) {
        ExistingProjectAdmissionFailure.GradleModelUnavailable,
        ExistingProjectAdmissionFailure.GradleModelIncomplete -> HostedReadRecovery.GradleModel.Required
        ExistingProjectAdmissionFailure.DumbMode -> HostedReadRecovery.Indexing.Required
        else -> HostedReadRecovery.ReviewFailure
    }

private fun HostedQueryFailure.ReadEpoch.specificRecovery(): HostedReadRecovery =
    when (cause) {
        ProjectReadEpochObservationFailure.GradleModelUnavailable,
        ProjectReadEpochObservationFailure.GradleModelIncomplete -> HostedReadRecovery.GradleModel.Required
        ProjectReadEpochObservationFailure.DumbMode -> HostedReadRecovery.Indexing.Required
        ProjectReadEpochObservationFailure.ReadPreempted -> HostedReadRecovery.RestartRead.Required
        else -> HostedReadRecovery.ReviewFailure
    }

private fun HostedQueryFailure.Freshness.specificRecovery(): HostedReadRecovery =
    when (val failure = cause) {
        VfsPassiveReadAdmissionFailure.DumbMode -> HostedReadRecovery.Indexing.Required
        VfsPassiveReadAdmissionFailure.Moved -> HostedReadRecovery.RestartRead.Required
        is VfsPassiveReadAdmissionFailure.Unavailable ->
            when (failure.cause) {
                VfsPassiveReadUnavailableCause.GradleModelUnavailable,
                VfsPassiveReadUnavailableCause.GradleModelIncomplete -> HostedReadRecovery.GradleModel.Required
                VfsPassiveReadUnavailableCause.ReadPreempted -> HostedReadRecovery.RestartRead.Required
                else -> HostedReadRecovery.ReviewFailure
            }
        VfsPassiveReadAdmissionFailure.Incomparable,
        VfsPassiveReadAdmissionFailure.ProjectDisposed -> HostedReadRecovery.ReviewFailure
    }
