package io.github.amichne.kast.runtime.hosted.lifecycle

import io.github.amichne.kast.protocol.contract.IdeHostRuntimeIdentity
import io.github.amichne.kast.protocol.contract.IdeHostStopRequirement
import io.github.amichne.kast.protocol.contract.IdeLifecycleCommand
import io.github.amichne.kast.protocol.contract.IdeLifecycleFailure
import io.github.amichne.kast.protocol.contract.IdeLifecycleResult
import java.util.concurrent.atomic.AtomicReference

internal enum class HostNativeSettlement {
    Settled,
    Busy,
    UnresolvedMutation,
}

/** One application-level owner converts Host work and durable mutation facts into settlement evidence. */
internal class HostedApplicationSettlement(
    private val admission: HostedApplicationAdmission,
    private val identity: IdeHostRuntimeIdentity,
    private val inspect: () -> HostNativeSettlement,
    private val hasPreparation: () -> Boolean,
) {
    private sealed interface Acknowledgment {
        data object Absent : Acknowledgment

        data class Admitted(val transaction: String) : Acknowledgment
    }

    private val acknowledgment = AtomicReference<Acknowledgment>(Acknowledgment.Absent)

    @Synchronized
    fun settle(command: IdeLifecycleCommand.SettleHost): IdeLifecycleResult {
        if (command.host != identity.hostLifetime) return blocked(IdeLifecycleFailure.WRONG_HOST)
        if (!TRANSACTION.matches(command.transaction)) return blocked(IdeLifecycleFailure.INVALID_REQUEST)
        return when (admission.settle(command.transaction)) {
            HostedApplicationAdmission.Settlement.Conflict -> blocked(IdeLifecycleFailure.REQUEST_CONFLICT)
            is HostedApplicationAdmission.Settlement.Busy -> pending(command)
            HostedApplicationAdmission.Settlement.Idle ->
                when (inspect()) {
                    HostNativeSettlement.Busy -> pending(command)
                    // Only a request can end the edit, so a fence that stays would block the repair as well.
                    HostNativeSettlement.UnresolvedMutation ->
                        when (admission.resume(command.transaction)) {
                            HostedApplicationAdmission.Resumption.Resumed ->
                                blocked(IdeLifecycleFailure.MUTATION_RECOVERY_REQUIRED)
                            HostedApplicationAdmission.Resumption.Conflict ->
                                blocked(IdeLifecycleFailure.REQUEST_CONFLICT)
                        }
                    HostNativeSettlement.Settled -> {
                        acknowledgment.set(Acknowledgment.Admitted(command.transaction))
                        IdeLifecycleResult.HostSettled(command.host, command.transaction, identity)
                    }
                }
        }
    }

    @Synchronized
    fun resume(command: IdeLifecycleCommand.ResumeHost): IdeLifecycleResult = resume(command, admitBusy = false)

    /**
     * Reopens the idle monitor's own fence. Native work ran with admission open before that fence, so it does not keep
     * the Host fenced; unresolved mutation evidence still does.
     */
    @Synchronized
    fun resumeIdleFence(command: IdeLifecycleCommand.ResumeHost): IdeLifecycleResult = resume(command, admitBusy = true)

    /** The same native and durable-mutation inspection that settlement uses, for a decision made before any fence. */
    fun inspectNative(): HostNativeSettlement = inspect()

    private fun resume(command: IdeLifecycleCommand.ResumeHost, admitBusy: Boolean): IdeLifecycleResult {
        if (command.host != identity.hostLifetime) return blocked(IdeLifecycleFailure.WRONG_HOST)
        when (inspect()) {
            HostNativeSettlement.Busy -> if (!admitBusy) return blocked(IdeLifecycleFailure.PROJECT_BUSY)
            HostNativeSettlement.UnresolvedMutation -> return blocked(IdeLifecycleFailure.MUTATION_RECOVERY_REQUIRED)
            HostNativeSettlement.Settled -> Unit
        }
        return when (admission.resume(command.transaction)) {
            HostedApplicationAdmission.Resumption.Resumed -> {
                acknowledgment.set(Acknowledgment.Absent)
                IdeLifecycleResult.HostResumed(command.host, command.transaction)
            }
            HostedApplicationAdmission.Resumption.Conflict -> blocked(IdeLifecycleFailure.REQUEST_CONFLICT)
        }
    }

    @Synchronized
    fun stop(command: IdeLifecycleCommand.StopHost): IdeLifecycleResult {
        if (command.host != identity.hostLifetime) return blocked(IdeLifecycleFailure.WRONG_HOST)
        if (command.requirement != IdeHostStopRequirement.SETTLED) return blocked(IdeLifecycleFailure.INVALID_REQUEST)
        val acknowledged = acknowledgment.get()
        if (!admission.settledFor(command.transaction) || inspect() != HostNativeSettlement.Settled)
            return blocked(IdeLifecycleFailure.PROJECT_BUSY)
        if (acknowledged !is Acknowledgment.Admitted || acknowledged.transaction != command.transaction)
            return blocked(IdeLifecycleFailure.PROJECT_BUSY)
        return IdeLifecycleResult.HostStopRequested(command.host, command.transaction, identity)
    }

    /**
     * Check before fencing so a pending recovery can still run. Repeat inside the fence because native work, a request
     * or another shutdown may have intervened. The acknowledgment alone may request normal IDE exit.
     */
    @Synchronized
    fun stopIfIdle(
        command: IdeLifecycleCommand.StopHost,
        indexing: () -> Boolean,
        stopReply: (IdeLifecycleResult.HostStopRequested) -> LifecycleReply,
    ): LifecycleReply {
        fun refuse(reason: IdeLifecycleFailure) = LifecycleReply.immediate(blocked(reason))
        if (command.host != identity.hostLifetime) return refuse(IdeLifecycleFailure.WRONG_HOST)
        val transaction = command.transaction
        if (command.requirement != IdeHostStopRequirement.IDLE || !TRANSACTION.matches(transaction))
            return refuse(IdeLifecycleFailure.INVALID_REQUEST)
        if (!admission.idleFor(0L)) return refuse(IdeLifecycleFailure.PROJECT_BUSY)
        val before = idleRejection(indexing)
        if (before != null) return refuse(before)
        if (admission.fenceIfIdle(transaction, 0L) != HostedApplicationAdmission.IdleFence.Fenced)
            return refuse(IdeLifecycleFailure.PROJECT_BUSY)
        var transferred = false
        try {
            val after = idleRejection(indexing)
            if (after != null) return refuse(after)
            val result = IdeLifecycleResult.HostStopRequested(command.host, transaction, identity)
            val reply = stopReply(result).onWriteFailure { releaseIdleStop(transaction) }
            acknowledgment.set(Acknowledgment.Admitted(transaction))
            transferred = true
            return reply
        } finally {
            if (!transferred) releaseIdleStop(transaction)
        }
    }

    private fun idleRejection(indexing: () -> Boolean): IdeLifecycleFailure? {
        if (hasPreparation() || indexing()) return IdeLifecycleFailure.PROJECT_BUSY
        return when (inspect()) {
            HostNativeSettlement.Busy -> IdeLifecycleFailure.PROJECT_BUSY
            HostNativeSettlement.UnresolvedMutation -> IdeLifecycleFailure.MUTATION_RECOVERY_REQUIRED
            HostNativeSettlement.Settled -> null
        }
    }

    /**
     * Opens admission again after an idle stop that did not end the Host. Admission was open before that stop, and a
     * change can be recovered only while it is open, so mutation evidence never keeps this fence. A fence that another
     * transaction holds stays. [reopened] runs only when this stop still held the fence.
     */
    @Synchronized
    fun releaseIdleStop(transaction: String, reopened: () -> Unit = {}) =
        when (admission.resume(transaction)) {
            HostedApplicationAdmission.Resumption.Resumed -> {
                acknowledgment.set(Acknowledgment.Absent)
                reopened()
            }
            HostedApplicationAdmission.Resumption.Conflict -> Unit
        }

    /** The synchronous unload veto does no SQLite or filesystem work on the EDT. */
    fun canUnload(): Boolean =
        admission.fencedAndIdle() && acknowledgment.get() is Acknowledgment.Admitted && !hasPreparation()

    private fun blocked(reason: IdeLifecycleFailure) = IdeLifecycleResult.Blocked(reason)

    private fun pending(command: IdeLifecycleCommand.SettleHost) =
        IdeLifecycleResult.HostSettling(command.host, command.transaction)

    companion object {
        private val TRANSACTION = Regex("[A-Za-z0-9._:-]{1,128}")
    }
}
