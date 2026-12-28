package io.github.amichne.kast.runtime.hosted.restore

import com.intellij.openapi.diagnostic.Logger
import com.intellij.openapi.project.Project
import io.github.amichne.kast.change.contract.LiveChangePlan
import io.github.amichne.kast.change.intellij.bindHostedEditFile
import io.github.amichne.kast.change.protocol.liveChangeEvidence
import io.github.amichne.kast.change.recovery.EditRestoreService
import io.github.amichne.kast.evidence.contract.MutationRecoveryEvidenceFailure
import io.github.amichne.kast.evidence.contract.RecoverySourcePath
import io.github.amichne.kast.kernel.OperationOutcome
import io.github.amichne.kast.kernel.ReadLimits
import io.github.amichne.kast.kernel.Refinement
import io.github.amichne.kast.protocol.contract.CanonicalOperation
import io.github.amichne.kast.protocol.contract.ChangeRestoreDecisionDocument
import io.github.amichne.kast.protocol.contract.ChangeRestoreQualification
import io.github.amichne.kast.protocol.contract.ChangeRestoreRejection
import io.github.amichne.kast.protocol.contract.ChangeRestoreResult
import io.github.amichne.kast.runtime.hosted.HostedChangeResources
import io.github.amichne.kast.runtime.hosted.HostedReadClock
import io.github.amichne.kast.runtime.hosted.HostedRequest
import io.github.amichne.kast.runtime.hosted.awaitHostedSmartMode
import io.github.amichne.kast.runtime.hosted.hostedProtocolText
import io.github.amichne.kast.runtime.hosted.retryPresemanticIndexing
import io.github.amichne.kast.workspace.contract.CanonicalWorkspaceRoot
import io.github.amichne.kast.workspace.contract.LiveSemanticReadReference
import io.github.amichne.kast.workspace.intellij.read.hosted.HostedPreWriteObservation
import io.github.amichne.kast.workspace.intellij.read.hosted.HostedQueryService
import io.github.amichne.kast.workspace.intellij.read.hosted.HostedReadDeadline
import io.github.amichne.kast.workspace.intellij.read.hosted.HostedSemanticReadContext
import io.github.amichne.kast.workspace.intellij.read.hosted.HostedSemanticReadResult

internal typealias HostedRestoreOutcome =
    OperationOutcome<ChangeRestoreResult, ChangeRestoreQualification, ChangeRestoreRejection>

/** The caller holds the mutation permit of the project, so no other edit of this Host can change the file. */
internal class HostedChangeRestore(
    private val project: Project,
    private val query: HostedQueryService,
    private val resources: HostedChangeResources,
    private val limits: ReadLimits,
) {
    suspend fun run(request: HostedRequest.RestoreChange): HostedRestoreOutcome {
        val targets =
            RestoreTargets(
                root = request.root,
                plans = resources.plans,
                history = resources.attempts::applicationHistory,
                resolutions = resources.resolutions,
            )
        val target =
            when (val found = targets.find(request.request.edit)) {
                is Refinement.Refined -> found.value
                is Refinement.Rejected -> return OperationOutcome.Rejected(found.failure)
            }
        val workspace =
            when (val observed = observeWorkspace(request.root)) {
                is Refinement.Refined -> observed.value
                is Refinement.Rejected -> return OperationOutcome.Rejected(observed.failure)
            }
        val answer = workspace.guard.use { guard -> end(target, request, guard) }
        return when (answer) {
            is Refinement.Refined ->
                OperationOutcome.Complete(
                    liveChangeEvidence(CanonicalOperation.CHANGE_RESTORE, workspace.reference, answer.value)
                )
            is Refinement.Rejected -> {
                log.info("kast_change stage=RESTORE outcome=REJECTED reason=${answer.failure::class.simpleName}")
                OperationOutcome.Rejected(answer.failure)
            }
        }
    }

    private fun end(
        target: RestoreTarget,
        request: HostedRequest.RestoreChange,
        guard: HostedPreWriteObservation,
    ): Refinement<ChangeRestoreResult, ChangeRestoreRejection> =
        when (target) {
            RestoreTarget.NothingUnfinished -> Refinement.Refined(ChangeRestoreResult.NothingUnfinished)
            is RestoreTarget.NotWritten -> Refinement.Refined(ChangeRestoreResult.NotWritten(target.plan.restoreEdit()))
            is RestoreTarget.Started -> restore(target.plan, request, guard)
        }

    private fun restore(
        plan: LiveChangePlan,
        request: HostedRequest.RestoreChange,
        guard: HostedPreWriteObservation,
    ): Refinement<ChangeRestoreResult, ChangeRestoreRejection> {
        val edit = plan.restoreEdit()
        val changed: ChangeRestoreDecisionDocument = request.request.changed
        val decision =
            when (val admitted = changed.admit(edit)) {
                is Refinement.Refined -> admitted.value
                is Refinement.Rejected -> return admitted
            }
        val source =
            when (val parsed = RecoverySourcePath.parse(plan.target.file.path.value)) {
                is Refinement.Refined -> parsed.value
                is Refinement.Rejected ->
                    return Refinement.Rejected(MutationRecoveryEvidenceFailure.CORRUPT_RECORD.restoreRejection())
            }
        return EditRestoreService(resources.journal, resources.resolutions)
            .restore(plan, decision, bindHostedEditFile(project, source, guard, limits))
            .answer(edit, hostedProtocolText(request.root.value))
    }

    private class ObservedWorkspace(val reference: LiveSemanticReadReference, val guard: HostedPreWriteObservation)

    /** After a stop the first request starts a new Host, which can still index the workspace. */
    private suspend fun observeWorkspace(
        root: CanonicalWorkspaceRoot
    ): Refinement<ObservedWorkspace, ChangeRestoreRejection> =
        when (
            val read =
                retryPresemanticIndexing(
                    read = { query.read(query.endpoint, root) { context -> context.observeWorkspace() } },
                    wait = { awaitHostedSmartMode(project) },
                    deadline = HostedReadDeadline(limits, HostedReadClock::now),
                )
        ) {
            is HostedSemanticReadResult.Completed -> read.value
            is HostedSemanticReadResult.Rejected -> {
                log.info("kast_change stage=${read.stage.name} outcome=REJECTED failure=READ_ADMISSION_REJECTED")
                Refinement.Rejected(ChangeRestoreRejection.WorkspaceUnavailable)
            }
        }

    private fun HostedSemanticReadContext.observeWorkspace(): Refinement<ObservedWorkspace, ChangeRestoreRejection> =
        when (val captured = prepareWriteObservation(authority.reference, model)) {
            is Refinement.Refined -> Refinement.Refined(ObservedWorkspace(authority.reference, captured.value))
            is Refinement.Rejected -> Refinement.Rejected(ChangeRestoreRejection.WorkspaceUnavailable)
        }

    private companion object {
        val log: Logger = Logger.getInstance(HostedChangeRestore::class.java)
    }
}
