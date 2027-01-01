package io.github.amichne.kast.distribution.cli

import java.time.Duration

/** Captures the shared sockets of [process] and retires it, as a forced reset does in two steps. */
internal fun NativeForceDaemonRuntime.retireObserved(
    process: ResetScopedProcess,
    allowance: Duration,
    observe: (ResetProcessObservation) -> Unit,
): LifecycleProcessObservation =
    when (val captured = NativeResetProcessRetirement.captureObserved(process, observe)) {
        is ResetSharedSocketCapture.Captured -> retireCapturedObserved(captured, allowance, observe)
        ResetSharedSocketCapture.Retired -> LifecycleProcessObservation.Absent
        ResetSharedSocketCapture.Rejected -> LifecycleProcessObservation.Unavailable
    }
