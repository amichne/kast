package io.github.amichne.kast.coordinator.runtime

import io.github.amichne.kast.distribution.managed.CanonicalRoot
import io.github.amichne.kast.kernel.Refinement
import io.github.amichne.kast.protocol.contract.GradleImportRejection
import io.github.amichne.kast.protocol.contract.GradleJvmRejection
import io.github.amichne.kast.protocol.contract.IdeLifecycleFailure
import io.github.amichne.kast.protocol.contract.IdeLifecycleResult
import io.github.amichne.kast.protocol.contract.IdeLifecycleStage
import io.github.amichne.kast.protocol.contract.IdeProjectTarget
import io.github.amichne.kast.protocol.contract.WorkspaceInspectionReadinessReason
import io.github.amichne.kast.protocol.contract.WorkspacePreparationBudget
import io.github.amichne.kast.protocol.contract.WorkspacePreparationDeadline
import io.github.amichne.kast.protocol.contract.WorkspacePreparationTiming
import java.util.UUID
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow

@JvmInline
internal value class WorkspacePreparationId private constructor(val value: UUID) {
    companion object {
        fun fresh() = WorkspacePreparationId(UUID.randomUUID())

        fun admit(raw: String): WorkspacePreparationId? = canonicalPreparationUuid(raw)?.let(::WorkspacePreparationId)
    }
}

/** Retains the exact root and native incarnations established by lifecycle readiness. */
internal class PreparedWorkspace private constructor(val root: CanonicalRoot, val host: UUID, val project: UUID) {
    val target: IdeProjectTarget
        get() = IdeProjectTarget(host.toString(), project.toString(), root.path.toString())

    companion object {
        fun admit(
            root: CanonicalRoot,
            target: IdeProjectTarget,
        ): Refinement<PreparedWorkspace, WorkspacePreparationFailure> {
            val host = canonicalPreparationUuid(target.host)
            val project = canonicalPreparationUuid(target.project)
            return if (target.root == root.path.toString() && host != null && project != null)
                Refinement.Refined(PreparedWorkspace(root, host, project))
            else Refinement.Rejected(WorkspacePreparationFailure.RESPONSE_REJECTED)
        }
    }
}

@kotlinx.serialization.Serializable
enum class WorkspacePreparationFailure {
    CAPACITY_EXCEEDED,
    CLOSED,
    UNKNOWN_OPERATION,
    REQUEST_ID_MISMATCH,
    RESPONSE_REJECTED,
    DEADLINE_EXCEEDED,
    INTERRUPTED,
    IDENTITY_REJECTED,
    ROOT_REJECTED,
}

internal sealed interface WorkspacePreparationOutcome {
    sealed interface Terminal : WorkspacePreparationOutcome

    data class Pending(val stage: IdeLifecycleStage) : WorkspacePreparationOutcome

    data class Complete(val workspace: PreparedWorkspace) : WorkspacePreparationOutcome.Terminal

    /** [waitingFor] is what the Host last waited for, when the time of this preparation ended first. */
    data class Rejected(
        val failure: WorkspacePreparationFailure,
        val waitingFor: WorkspaceInspectionReadinessReason? = null,
    ) : WorkspacePreparationOutcome.Terminal {
        fun demandCause() = WorkspaceDemandCause.Preparation(failure, waitingFor)
    }

    data class Blocked(
        val reason: IdeLifecycleFailure,
        val preparation: WorkspacePreparationTiming? = null,
        val exchange: io.github.amichne.kast.protocol.contract.IdeLifecycleExchangeFailure? = null,
        val gradleJvm: GradleJvmRejection? = null,
        val gradleImport: GradleImportRejection? = null,
    ) : WorkspacePreparationOutcome.Terminal {
        constructor(
            result: IdeLifecycleResult.Blocked
        ) : this(result.reason, result.preparation, result.exchange, result.gradleJvm, result.gradleImport)

        fun demandCause() =
            WorkspaceDemandCause.Lifecycle(
                reason = reason,
                gradleJvm = gradleJvm,
                gradleImport = gradleImport,
                waitingFor = preparation?.waitingFor,
            )
    }
}

internal class WorkspacePreparation
internal constructor(
    val id: WorkspacePreparationId,
    val root: CanonicalRoot,
    internal val deadline: WorkspacePreparationDeadline =
        WorkspacePreparationDeadline.start(WorkspacePreparationBudget.limit, 0),
) {
    internal var lastStage = IdeLifecycleStage.OPENING
    internal var lastWait: WorkspaceInspectionReadinessReason? = null
    internal val mutable =
        MutableStateFlow<WorkspacePreparationOutcome>(WorkspacePreparationOutcome.Pending(IdeLifecycleStage.OPENING))
    val state: StateFlow<WorkspacePreparationOutcome>
        get() = mutable

    internal fun expired() =
        WorkspacePreparationOutcome.Rejected(WorkspacePreparationFailure.DEADLINE_EXCEEDED, lastWait)
}

internal fun canonicalPreparationUuid(raw: String): UUID? =
    try {
        UUID.fromString(raw).takeIf { it.toString() == raw }
    } catch (_: IllegalArgumentException) {
        null
    }

internal data class NativePreparationProgress(val host: UUID, val stage: IdeLifecycleStage)

internal fun admitPreparationProgress(
    pending: IdeLifecycleResult.Pending,
    id: WorkspacePreparationId,
    previous: NativePreparationProgress?,
): Refinement<NativePreparationProgress, WorkspacePreparationFailure> {
    fun reject() = Refinement.Rejected(WorkspacePreparationFailure.RESPONSE_REJECTED)
    if (pending.requestId != id.value.toString())
        return Refinement.Rejected(WorkspacePreparationFailure.REQUEST_ID_MISMATCH)
    val host = canonicalPreparationUuid(pending.host) ?: return reject()
    if (previous != null) {
        if (host != previous.host) return reject()
        if (pending.stage.ordinal < previous.stage.ordinal) return reject()
    }
    return when (pending.stage) {
        IdeLifecycleStage.OPENING,
        IdeLifecycleStage.IMPORTING,
        IdeLifecycleStage.ADMISSION -> Refinement.Refined(NativePreparationProgress(host, pending.stage))
        IdeLifecycleStage.PRESENTING,
        IdeLifecycleStage.CLOSING -> reject()
    }
}
