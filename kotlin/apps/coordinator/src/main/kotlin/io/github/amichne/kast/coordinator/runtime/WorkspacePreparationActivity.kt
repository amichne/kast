package io.github.amichne.kast.coordinator.runtime

import io.github.amichne.kast.distribution.contract.configuration.ConfigurationSwitch
import io.github.amichne.kast.protocol.contract.GradleImportFailureCause
import io.github.amichne.kast.protocol.contract.GradleJvmRejection
import io.github.amichne.kast.protocol.contract.IdeLifecycleFailure
import io.github.amichne.kast.protocol.contract.IdeLifecycleStage
import io.github.amichne.kast.protocol.contract.WorkspacePreparationTiming
import java.io.PrintStream
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json

@Serializable
internal data class WorkspacePreparationActivity(
    val requestId: String,
    val outcome: WorkspacePreparationActivityOutcome,
    val event: String = "workspace-preparation",
    @kotlinx.serialization.EncodeDefault(kotlinx.serialization.EncodeDefault.Mode.NEVER)
    val preparation: WorkspacePreparationTiming? = null,
    @kotlinx.serialization.EncodeDefault(kotlinx.serialization.EncodeDefault.Mode.NEVER)
    val exchange: io.github.amichne.kast.protocol.contract.IdeLifecycleExchangeFailure? = null,
)

/** Bounded stage and terminal evidence; contains no roots, requests, source, or approval payloads. */
@Serializable
internal sealed interface WorkspacePreparationActivityOutcome {
    @Serializable
    @SerialName("pending")
    data class Pending(val stage: IdeLifecycleStage) : WorkspacePreparationActivityOutcome

    @Serializable @SerialName("completed") data object Completed : WorkspacePreparationActivityOutcome

    @Serializable @SerialName("joined") data object Joined : WorkspacePreparationActivityOutcome

    @Serializable
    @SerialName("reused")
    data class Reused(val host: String, val project: String) : WorkspacePreparationActivityOutcome

    @Serializable
    @SerialName("rejected")
    data class Rejected(val failure: WorkspacePreparationFailure) : WorkspacePreparationActivityOutcome

    @Serializable
    @SerialName("blocked")
    data class Blocked(
        val reason: IdeLifecycleFailure,
        @kotlinx.serialization.EncodeDefault(kotlinx.serialization.EncodeDefault.Mode.NEVER)
        val gradleJvm: GradleJvmRejection? = null,
        @kotlinx.serialization.EncodeDefault(kotlinx.serialization.EncodeDefault.Mode.NEVER)
        val gradleImportCause: GradleImportFailureCause? = null,
    ) : WorkspacePreparationActivityOutcome

    @Serializable
    @SerialName("checking_host")
    data class CheckingHost(val previousRequestId: String) : WorkspacePreparationActivityOutcome

    @Serializable
    @SerialName("retrying_host")
    data class RetryingHost(val previousRequestId: String) : WorkspacePreparationActivityOutcome

    @Serializable
    @SerialName("waiting_after_shared_deadline")
    data class WaitingAfterSharedDeadline(
        val previousRequestId: String,
        val nextRequestId: String,
        val expired: WorkspacePreparationTiming,
    ) : WorkspacePreparationActivityOutcome

    @Serializable
    @SerialName("waiting_after_exchange_deadline")
    data class WaitingAfterExchangeDeadline(val nativeRequestId: String, val host: String) :
        WorkspacePreparationActivityOutcome
}

internal fun interface WorkspacePreparationObserver {
    fun observe(activity: WorkspacePreparationActivity)

    data object Disabled : WorkspacePreparationObserver {
        override fun observe(activity: WorkspacePreparationActivity) = Unit
    }
}

internal class JsonLineWorkspacePreparationObserver(
    private val output: PrintStream,
    private val debug: ConfigurationSwitch = ConfigurationSwitch.DISABLED,
) : WorkspacePreparationObserver {
    private val json = Json { encodeDefaults = true }

    @Synchronized
    override fun observe(activity: WorkspacePreparationActivity) {
        if (debug == ConfigurationSwitch.ENABLED)
            output.println(json.encodeToString(WorkspacePreparationActivity.serializer(), activity))
    }
}

internal fun WorkspacePreparation.activity(timing: WorkspacePreparationTiming? = null): WorkspacePreparationActivity =
    WorkspacePreparationActivity(
        id.value.toString(),
        when (val value = state.value) {
            is WorkspacePreparationOutcome.Pending -> WorkspacePreparationActivityOutcome.Pending(value.stage)
            is WorkspacePreparationOutcome.Complete -> WorkspacePreparationActivityOutcome.Completed
            is WorkspacePreparationOutcome.Rejected -> WorkspacePreparationActivityOutcome.Rejected(value.failure)
            is WorkspacePreparationOutcome.Blocked ->
                WorkspacePreparationActivityOutcome.Blocked(value.reason, value.gradleJvm, value.gradleImport?.cause)
        },
        preparation = timing,
        exchange = (state.value as? WorkspacePreparationOutcome.Blocked)?.exchange,
    )
