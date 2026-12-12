package io.github.amichne.kast.platform.process

import io.github.amichne.kast.distribution.managed.ManagedHeadlessInstallation
import io.github.amichne.kast.kernel.Refinement
import java.util.concurrent.CompletionStage
import java.util.concurrent.ExecutionException
import java.util.concurrent.TimeUnit
import java.util.concurrent.TimeoutException

enum class ProcessObservationFailure {
    UNAVAILABLE,
    START_MISMATCH,
    EXECUTABLE_MISMATCH,
}

/** Adopted Hosts supply exit notification only. They do not transfer child or shutdown rights. */
fun watchHost(
    pid: Long,
    startedAtMillis: Long,
    executable: String,
): Refinement<CompletionStage<Unit>, ProcessObservationFailure> {
    if (pid <= 0) return Refinement.Rejected(ProcessObservationFailure.UNAVAILABLE)
    val handle = ProcessHandle.of(pid).orElse(null) ?: return Refinement.Rejected(ProcessObservationFailure.UNAVAILABLE)
    if (!handle.isAlive) return Refinement.Rejected(ProcessObservationFailure.UNAVAILABLE)
    val info = handle.info()
    if (info.startInstant().orElse(null)?.toEpochMilli() != startedAtMillis) {
        return Refinement.Rejected(ProcessObservationFailure.START_MISMATCH)
    }
    if (info.command().orElse(null) != executable)
        return Refinement.Rejected(ProcessObservationFailure.EXECUTABLE_MISMATCH)
    if (handle == ProcessHandle.current()) return Refinement.Rejected(ProcessObservationFailure.UNAVAILABLE)
    return Refinement.Refined(handle.onExit().thenApply { Unit })
}

/** Narrow control of the exact same-user executable nominated by the private endpoint. */
class ManagedHostControl
private constructor(
    private val handle: ProcessHandle,
    private val startedAtMillis: Long,
    private val executable: String,
) {
    fun awaitExit(seconds: Long, exited: () -> Boolean): Boolean {
        if (!handle.isAlive) return true
        val start = handle.info().startInstant().orElse(null) ?: return false
        if (start.toEpochMilli() != startedAtMillis) return true
        return try {
            handle.onExit().get(seconds, TimeUnit.SECONDS)
            true
        } catch (_: TimeoutException) {
            exited()
        } catch (_: ExecutionException) {
            false
        }
    }

    /** Called after Control has settled the Host. Never signal a replacement or an unobserved process. */
    fun terminate(): Boolean {
        if (!handle.isAlive) return true
        val info = handle.info()
        val start = info.startInstant().orElse(null) ?: return false
        if (start.toEpochMilli() != startedAtMillis) return true
        if (!matchesOwner(info, executable)) return false
        return handle.destroy() || !handle.isAlive
    }

    companion object {
        fun observe(
            installation: ManagedHeadlessInstallation,
            pid: Long,
            startedAtMillis: Long,
        ): Refinement<ManagedHostControl, ProcessObservationFailure> {
            if (pid <= 0) return Refinement.Rejected(ProcessObservationFailure.UNAVAILABLE)
            val handle = ProcessHandle.of(pid).orElse(null)
            if (handle == null || !handle.isAlive) return Refinement.Rejected(ProcessObservationFailure.UNAVAILABLE)
            val info = handle.info()
            if (info.startInstant().orElse(null)?.toEpochMilli() != startedAtMillis) {
                return Refinement.Rejected(ProcessObservationFailure.START_MISMATCH)
            }
            val executable = installation.launch.executable
            if (!matchesOwner(info, executable))
                return Refinement.Rejected(ProcessObservationFailure.EXECUTABLE_MISMATCH)
            if (handle == ProcessHandle.current()) return Refinement.Rejected(ProcessObservationFailure.UNAVAILABLE)
            return Refinement.Refined(ManagedHostControl(handle, startedAtMillis, executable))
        }

        private fun matchesOwner(info: ProcessHandle.Info, executable: String): Boolean {
            val owner = info.user().orElse(null) ?: return false
            return owner == System.getProperty("user.name") && info.command().orElse(null) == executable
        }
    }
}
