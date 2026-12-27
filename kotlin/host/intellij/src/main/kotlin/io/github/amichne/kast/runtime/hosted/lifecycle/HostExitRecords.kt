package io.github.amichne.kast.runtime.hosted.lifecycle

import com.intellij.openapi.diagnostic.Logger
import io.github.amichne.kast.distribution.contract.HostExitIndexState
import io.github.amichne.kast.distribution.contract.HostExitReason
import io.github.amichne.kast.distribution.contract.HostExitRecord
import io.github.amichne.kast.protocol.contract.IdeHostRuntimeIdentity
import io.github.amichne.kast.protocol.contract.IdeLifecycleResult
import java.nio.file.Path
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json

/** Records that an acknowledged stop requested exit, and retracts that record when admission resumes. */
internal sealed interface HostExitEvidence {
    fun record(reason: HostExitReason)

    fun retract()

    /** Desktop Hosts have no private state; nothing records their exits. */
    data object Unrecorded : HostExitEvidence {
        override fun record(reason: HostExitReason) = Unit

        override fun retract() = Unit
    }
}

@Serializable
internal enum class HostExitRecordAction {
    RECORD,
    RETRACT,
}

@Serializable
internal enum class HostExitRecordOutcome {
    WRITTEN,
    REMOVED,
    ABSENT,
    FAILED,
}

@Serializable
internal data class HostExitRecordObservation(
    val action: HostExitRecordAction,
    val outcome: HostExitRecordOutcome,
    val reason: HostExitReason? = null,
)

/**
 * The only Host writer of `host-exit.json`. A failed write leaves no record, so the exit proceeds and the private state
 * is simply never offered as evidence of a clean stop.
 */
internal class HostExitRecords(
    state: Path,
    private val hostLifetime: String,
    private val indexing: () -> Boolean,
    private val observe: (HostExitRecordObservation) -> Unit,
) : HostExitEvidence {
    private val file = HostStateFile(state, HostExitRecord.FILE_NAME)

    override fun record(reason: HostExitReason) {
        val index = if (indexing()) HostExitIndexState.DUMB else HostExitIndexState.SMART
        val encoded = JSON.encodeToString(HostExitRecord.serializer(), HostExitRecord(reason, index, hostLifetime))
        val outcome =
            when (file.replace(encoded)) {
                HostStateReplacement.REPLACED -> HostExitRecordOutcome.WRITTEN
                HostStateReplacement.FAILED -> HostExitRecordOutcome.FAILED
            }
        observe(HostExitRecordObservation(HostExitRecordAction.RECORD, outcome, reason))
    }

    override fun retract() {
        val outcome =
            when (file.remove()) {
                HostStateRemoval.REMOVED -> HostExitRecordOutcome.REMOVED
                HostStateRemoval.ABSENT -> HostExitRecordOutcome.ABSENT
                HostStateRemoval.FAILED -> HostExitRecordOutcome.FAILED
            }
        observe(HostExitRecordObservation(HostExitRecordAction.RETRACT, outcome))
    }

    companion object {
        private val JSON = Json { encodeDefaults = true }

        fun forManagedHost(host: ManagedHeadlessHost?, hostLifetime: String): HostExitEvidence =
            if (host == null) HostExitEvidence.Unrecorded
            else {
                val logger = Logger.getInstance(HostExitRecords::class.java)
                HostExitRecords(host.environment.state, hostLifetime, ::observeHostIndexing) { observation ->
                    logger.info(
                        "kast_host_exit_record " +
                            JSON.encodeToString(HostExitRecordObservation.serializer(), observation)
                    )
                }
            }
    }
}

@Serializable
internal enum class IdleStopOutcome {
    /** The acknowledged exit did not happen in time; admission reopened. */
    VETOED
}

@Serializable internal data class IdleStopObservation(val outcome: IdleStopOutcome)

/**
 * Requests exit for an acknowledged idle stop. Its transaction belongs to one request, so no later exchange can release
 * the fence. A Host that still runs after [EXIT_LIMIT_MILLIS] therefore opens admission again by itself.
 */
internal class IdleStopExit(
    private val scope: CoroutineScope,
    private val settlement: HostedApplicationSettlement,
    private val evidence: HostExitEvidence,
    private val requestExit: () -> Unit,
    private val observe: (IdleStopObservation) -> Unit,
) {
    fun stopReply(result: IdeLifecycleResult.HostStopRequested): LifecycleReply =
        LifecycleReply.afterAcknowledgment(result) {
            evidence.record(HostExitReason.SETTLED)
            requestExit()
            scope.launch {
                delay(EXIT_LIMIT_MILLIS)
                settlement.releaseIdleStop(result.transaction) {
                    evidence.retract()
                    observe(IdleStopObservation(IdleStopOutcome.VETOED))
                }
            }
        }

    companion object {
        /** Longer than the 60 seconds that Control waits for a seed Host to exit. */
        const val EXIT_LIMIT_MILLIS = 90_000L
    }
}

/** Joins the stop paths to the managed Host's exit evidence and, for a finite policy, starts the idle monitor. */
internal class HostExitControl
private constructor(private val evidence: HostExitEvidence, val idleStop: IdleStopExit, val idle: Job?) {
    /** An explicit stop records its exit only after the acknowledgment reaches Control. */
    fun stopReply(result: IdeLifecycleResult.HostStopRequested): LifecycleReply =
        LifecycleReply.afterAcknowledgment(result) {
            evidence.record(HostExitReason.SETTLED)
            requestSettledHostExit()
        }

    /** Resumed admission means the Host will keep running, so an earlier exit record no longer holds. */
    fun resumed(result: IdeLifecycleResult): IdeLifecycleResult = result.also {
        if (it is IdeLifecycleResult.HostResumed) evidence.retract()
    }

    companion object {
        fun start(
            scope: CoroutineScope,
            admission: HostedApplicationAdmission,
            settlement: HostedApplicationSettlement,
            identity: IdeHostRuntimeIdentity,
            hasActivePreparation: () -> Boolean,
        ): HostExitControl {
            val host = ManagedHeadlessHost.current()
            val evidence = HostExitRecords.forManagedHost(host, identity.hostLifetime)
            val idle =
                launchHostIdleShutdown(
                    scope,
                    host?.idleShutdown,
                    admission,
                    settlement,
                    identity,
                    evidence,
                    hasActivePreparation,
                )
            val logger = Logger.getInstance(IdleStopExit::class.java)
            val idleStop =
                IdleStopExit(
                    scope = scope,
                    settlement = settlement,
                    evidence = evidence,
                    requestExit = ::requestSettledHostExit,
                    observe = { observation ->
                        logger.warn(
                            "kast_idle_stop " + Json.encodeToString(IdleStopObservation.serializer(), observation)
                        )
                    },
                )
            return HostExitControl(evidence, idleStop, idle)
        }
    }
}
