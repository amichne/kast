package io.github.amichne.kast.coordinator.ide

import jdk.jfr.Category
import jdk.jfr.Event
import jdk.jfr.FlightRecorder
import jdk.jfr.Label
import jdk.jfr.Name
import jdk.jfr.StackTrace

/** Effect-boundary stages, with no workspace paths, requests, or peer payloads in recordings. */
internal enum class HostStage {
    LIFECYCLE_PREPARATION,
    LIFECYCLE_INSPECTION,
    DESCRIPTOR_ADMISSION,
    STATUS_EXCHANGE,
    OPERATION_EXCHANGE,
}

internal enum class HostStageOutcome {
    RETURNED,
    THREW,
}

@Name("io.github.amichne.kast.HostStage")
@Label("Kast Host stage")
@Category("Kast")
@StackTrace(false)
internal class HostStageEvent : Event() {
    @Label("Stage") var stage: String = ""
    @Label("Outcome") var outcome: String = ""
}

internal inline fun <Value> observeHostStage(stage: HostStage, crossinline action: () -> Value): Value {
    if (!FlightRecorder.isInitialized()) return action()
    val event = HostStageEvent()
    if (!event.isEnabled) return action()
    event.stage = stage.name
    event.begin()
    var outcome = HostStageOutcome.THREW
    try {
        return action().also { outcome = HostStageOutcome.RETURNED }
    } finally {
        event.outcome = outcome.name
        event.end()
        event.commit()
    }
}
