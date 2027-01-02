package io.github.amichne.kast.runtime.hosted.lifecycle

import io.github.amichne.kast.protocol.contract.IdeLifecycleCommand
import io.github.amichne.kast.protocol.contract.IdeLifecycleResult
import io.github.amichne.kast.protocol.contract.IdeLifecycleStage
import io.github.amichne.kast.protocol.contract.WorkspaceInspectionReadinessReason

/** One accepted command and its latest result. The owning state guards every transition with its monitor. */
internal class LifecycleOperation private constructor(val command: IdeLifecycleCommand, private var phase: Phase) {
    private sealed interface Phase {
        data class Running(val pending: IdeLifecycleResult.Pending) : Phase

        data class Settled(val result: IdeLifecycleResult, val read: Boolean, val contactNanos: Long) : Phase
    }

    val result: IdeLifecycleResult
        get() =
            when (val current = phase) {
                is Phase.Running -> current.pending
                is Phase.Settled -> current.result
            }

    fun advance(stage: IdeLifecycleStage) {
        when (val current = phase) {
            is Phase.Running -> phase = Phase.Running(current.pending.copy(stage = stage))
            is Phase.Settled -> Unit
        }
    }

    fun waitFor(reason: WorkspaceInspectionReadinessReason?) {
        when (val current = phase) {
            is Phase.Running -> phase = Phase.Running(current.pending.copy(waitingFor = reason))
            is Phase.Settled -> Unit
        }
    }

    /** The first terminal result stands. */
    fun settle(result: IdeLifecycleResult, nowNanos: Long) {
        when (phase) {
            is Phase.Running -> phase = Phase.Settled(result, read = false, contactNanos = nowNanos)
            is Phase.Settled -> Unit
        }
    }

    /** Gives the result to a client, and records that a settled one was read. */
    fun read(nowNanos: Long): IdeLifecycleResult {
        when (val current = phase) {
            is Phase.Running -> Unit
            is Phase.Settled -> phase = current.copy(read = true, contactNanos = nowNanos)
        }
        return result
    }

    fun retention(nowNanos: Long): LifecycleRetention =
        when (val current = phase) {
            is Phase.Running -> LifecycleRetention.Needed
            is Phase.Settled -> {
                val silentNanos = nowNanos - current.contactNanos
                if (current.read || silentNanos >= RESULT_WAIT_NANOS) LifecycleRetention.History(silentNanos)
                else LifecycleRetention.Needed
            }
        }

    companion object {
        fun running(command: IdeLifecycleCommand, pending: IdeLifecycleResult.Pending) =
            LifecycleOperation(command, Phase.Running(pending))

        /** The reply to [command] itself carries [result], so no later question for it is necessary. */
        fun answered(command: IdeLifecycleCommand, result: IdeLifecycleResult, nowNanos: Long) =
            LifecycleOperation(command, Phase.Settled(result, read = true, contactNanos = nowNanos))
    }
}

internal sealed interface LifecycleRetention {
    /** The operation runs, or a client can still ask for its result. */
    data object Needed : LifecycleRetention

    /**
     * A client read the result, or none asked for it for [RESULT_WAIT_NANOS]. A read reply can still get lost on its
     * way, so the client that asks again needs the most recent history to stay longest.
     */
    data class History(val silentNanos: Long) : LifecycleRetention
}

/** Makes room for one operation. It removes the history that was silent longest, and never a needed operation. */
internal fun MutableMap<LifecycleRequest, LifecycleOperation>.reclaimHistory(capacity: Int, nowNanos: Long): Boolean =
    size < capacity ||
        entries
            .mapNotNull { (request, operation) ->
                (operation.retention(nowNanos) as? LifecycleRetention.History)?.let { request to it.silentNanos }
            }
            .maxByOrNull { (_, silentNanos) -> silentNanos }
            ?.let { (request, _) -> remove(request) } != null

/**
 * A waiting client asks for its result every 100 ms, or after about 10 s when Host replies are lost. A client that is
 * silent for longer than this has ended, or never reads the result, as a session hook does.
 */
private const val RESULT_WAIT_NANOS = 60_000_000_000L
