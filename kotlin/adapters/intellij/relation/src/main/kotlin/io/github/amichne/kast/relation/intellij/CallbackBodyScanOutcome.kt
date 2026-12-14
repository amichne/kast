package io.github.amichne.kast.relation.intellij

import io.github.amichne.kast.workspace.intellij.read.IntellijReadCounter
import io.github.amichne.kast.workspace.intellij.read.IntellijReadObservation

/** Native inventory drainage only; neither outcome establishes static callback activation. */
internal enum class CallbackBodyScanOutcome {
    EXHAUSTED,
    STOPPED,
}

/**
 * A formal scan of a declared callable. An abstract, `expect`, or `external` callable declares no body, so its
 * implementation decides whether the parameter runs; a scan finds nothing to drain and cannot prove absence.
 */
internal sealed interface CallbackFormalBodyScan {
    data class Entered(val outcome: CallbackBodyScanOutcome) : CallbackFormalBodyScan

    data object Bodiless : CallbackFormalBodyScan
}

/** Enters the native traversal only for a declared [body]; a missing body is observed and never entered. */
internal fun <B : Any> observeCallbackFormalBodyScan(
    observation: IntellijReadObservation,
    body: B?,
    processBody: (B) -> Boolean,
): CallbackFormalBodyScan {
    if (body == null) {
        observation.count(IntellijReadCounter.CALLBACK_BODY_SCANS_BODILESS)
        return CallbackFormalBodyScan.Bodiless
    }
    return CallbackFormalBodyScan.Entered(observeCallbackBodyScan(observation) { processBody(body) })
}

/** The native traversal reports a Boolean at this boundary; observations never replace its outcome. */
internal fun observeCallbackBodyScan(
    observation: IntellijReadObservation,
    processBody: () -> Boolean,
): CallbackBodyScanOutcome {
    observation.count(IntellijReadCounter.CALLBACK_BODY_SCANS)
    var outcome = CallbackBodyScanOutcome.STOPPED
    try {
        outcome = if (processBody()) CallbackBodyScanOutcome.EXHAUSTED else CallbackBodyScanOutcome.STOPPED
        return outcome
    } finally {
        // Cancellation and native failure retain entered-but-undrained evidence and propagate unchanged.
        observation.count(
            when (outcome) {
                CallbackBodyScanOutcome.EXHAUSTED -> IntellijReadCounter.CALLBACK_BODY_SCANS_COMPLETED
                CallbackBodyScanOutcome.STOPPED -> IntellijReadCounter.CALLBACK_BODY_SCANS_INCOMPLETE
            }
        )
    }
}
