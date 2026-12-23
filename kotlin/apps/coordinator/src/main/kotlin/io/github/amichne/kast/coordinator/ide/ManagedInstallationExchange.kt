package io.github.amichne.kast.coordinator.ide

import io.github.amichne.kast.kernel.Refinement
import io.github.amichne.kast.protocol.contract.IdeHostStopRequirement
import io.github.amichne.kast.protocol.contract.IdeLifecycleCapabilityName
import io.github.amichne.kast.protocol.contract.IdeLifecycleCommand
import io.github.amichne.kast.protocol.contract.IdeLifecycleFailure
import io.github.amichne.kast.protocol.contract.IdeLifecycleResult
import java.nio.file.Path

/** Management commands reach a Host only through its inspected identity and advertised capability. */
internal fun manageInspectedInstallation(
    inspected: IdeLifecycleResult,
    command: IdeLifecycleCommand,
    exchange: (Path, IdeLifecycleCommand) -> IdeLifecycleResult,
): IdeLifecycleResult {
    if (inspected !is IdeLifecycleResult.Inspected) return inspected
    if (command == IdeLifecycleCommand.Inspect) return inspected
    val (host, capability) =
        when (command) {
            is IdeLifecycleCommand.SettleHost -> command.host to IdeLifecycleCapabilityName.HOST_SETTLEMENT
            is IdeLifecycleCommand.ResumeHost -> command.host to IdeLifecycleCapabilityName.HOST_SETTLEMENT
            is IdeLifecycleCommand.StopHost -> command.host to IdeLifecycleCapabilityName.HOST_NORMAL_STOP
            else -> return IdeLifecycleResult.Blocked(IdeLifecycleFailure.INVALID_REQUEST)
        }
    inspected.managementTargetFailure(host, capability)?.let {
        return IdeLifecycleResult.Blocked(it)
    }
    // Older Hosts can support ordinary shutdown without understanding the idle-only condition.
    if (command is IdeLifecycleCommand.StopHost && command.requirement == IdeHostStopRequirement.IDLE) {
        when (val admitted = admitHostedCompatibility(inspected)) {
            is Refinement.Rejected -> return IdeLifecycleResult.Blocked(admitted.failure)
            is Refinement.Refined -> Unit
        }
    }
    return exchange(Path.of(inspected.home), command)
}

private fun IdeLifecycleResult.Inspected.managementTargetFailure(
    expectedHost: String,
    required: IdeLifecycleCapabilityName,
): IdeLifecycleFailure? {
    if (host != expectedHost) return IdeLifecycleFailure.WRONG_HOST
    val identity = runtimeIdentity ?: return IdeLifecycleFailure.CAPABILITY_MISMATCH
    if (identity.ideaHome != home || identity.hostLifetime != host) return IdeLifecycleFailure.HOST_IDENTITY_MISMATCH
    if (identity.pid <= 0 || identity.processStartEpochMillis <= 0) return IdeLifecycleFailure.HOST_IDENTITY_MISMATCH
    if (required !in capabilities) return IdeLifecycleFailure.CAPABILITY_MISMATCH
    return null
}
