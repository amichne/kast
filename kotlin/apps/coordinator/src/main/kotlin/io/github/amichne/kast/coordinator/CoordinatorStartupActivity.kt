package io.github.amichne.kast.coordinator

import java.io.PrintStream
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json

/** Ordered, bounded effect stages for one coordinator startup. */
internal enum class CoordinatorStartupStage {
    READINESS_ACQUISITION,
    INSTALLATION_OWNERSHIP,
    WORKER_CONTROL,
    HOST_ADMISSION,
    PUBLIC_SERVER,
    READINESS_PUBLICATION,
}

/** Closed startup rejection evidence, retaining each exact finite cause. */
internal sealed interface CoordinatorStartupRejection {
    data class Coordinator(val failure: CoordinatorServerFailure) : CoordinatorStartupRejection

    data class HostAdmission(val failure: InstalledCoordinatorServerConfigurationFailure) : CoordinatorStartupRejection

    data class Server(val failure: InstalledCoordinatorServerFailure) : CoordinatorStartupRejection
}

/** Payload-free lifecycle evidence emitted at the coordinator startup boundary. */
internal sealed interface CoordinatorStartupActivity {
    val stage: CoordinatorStartupStage

    data class Started(override val stage: CoordinatorStartupStage) : CoordinatorStartupActivity

    data class Completed(override val stage: CoordinatorStartupStage) : CoordinatorStartupActivity

    data class Rejected(
        override val stage: CoordinatorStartupStage,
        val rejection: CoordinatorStartupRejection,
    ) : CoordinatorStartupActivity
}

internal enum class CoordinatorStartupActivityPublication {
    PUBLISHED,
    SKIPPED,
    REJECTED,
}

internal fun interface CoordinatorStartupActivitySink {
    fun publish(activity: CoordinatorStartupActivity): CoordinatorStartupActivityPublication

    data object Disabled : CoordinatorStartupActivitySink {
        override fun publish(activity: CoordinatorStartupActivity): CoordinatorStartupActivityPublication =
            CoordinatorStartupActivityPublication.SKIPPED
    }
}

/** One line of the service log. An absent [reason] is omitted. */
@Serializable
private data class CoordinatorStartupActivityDocument(
    val component: String,
    val event: String,
    val stage: String,
    val outcome: String,
    val reason: String? = null,
)

private fun CoordinatorStartupActivity.document(): CoordinatorStartupActivityDocument {
    val started =
        CoordinatorStartupActivityDocument(
            component = "kast-coordinator",
            event = "coordinator-startup-stage",
            stage = stage.wireName(),
            outcome = "started",
        )
    return when (this) {
        is CoordinatorStartupActivity.Started -> started
        is CoordinatorStartupActivity.Completed -> started.copy(outcome = "completed")
        is CoordinatorStartupActivity.Rejected -> started.copy(outcome = "rejected", reason = rejection.wireName())
    }
}

/** Synchronized structured coordinator startup progress for the launchd service log. */
internal class JsonLineCoordinatorStartupActivitySink(private val output: PrintStream) :
    CoordinatorStartupActivitySink {
    @Synchronized
    override fun publish(activity: CoordinatorStartupActivity): CoordinatorStartupActivityPublication {
        output.println(Json.encodeToString(activity.document()))
        return if (output.checkError()) {
            CoordinatorStartupActivityPublication.REJECTED
        } else {
            CoordinatorStartupActivityPublication.PUBLISHED
        }
    }
}

/** Best-effort effect adapter: telemetry cannot change coordinator startup semantics. */
internal class CoordinatorStartupActivityPublisher(private val sink: CoordinatorStartupActivitySink) {
    fun started(stage: CoordinatorStartupStage) = publish(CoordinatorStartupActivity.Started(stage))

    fun completed(stage: CoordinatorStartupStage) = publish(CoordinatorStartupActivity.Completed(stage))

    fun rejected(
        stage: CoordinatorStartupStage,
        rejection: CoordinatorStartupRejection,
    ) = publish(CoordinatorStartupActivity.Rejected(stage, rejection))

    private fun publish(activity: CoordinatorStartupActivity) {
        try {
            sink.publish(activity)
        } catch (_: RuntimeException) {
            // Telemetry is deliberately unable to alter coordinator startup.
        }
    }
}

private fun CoordinatorStartupStage.wireName(): String = name.lowercase().replace('_', '-')

private fun CoordinatorStartupRejection.wireName(): String =
    when (this) {
        is CoordinatorStartupRejection.Coordinator -> "coordinator-${failure.name.lowercase().replace('_', '-')}"
        is CoordinatorStartupRejection.HostAdmission -> "host-admission-${failure.name.lowercase().replace('_', '-')}"
        is CoordinatorStartupRejection.Server -> failure.name.lowercase().replace('_', '-')
    }
