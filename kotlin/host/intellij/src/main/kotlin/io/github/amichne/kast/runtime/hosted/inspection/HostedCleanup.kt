package io.github.amichne.kast.runtime.hosted.inspection

import com.intellij.openapi.diagnostic.Logger
import com.intellij.openapi.project.Project
import io.github.amichne.kast.change.intellij.CleanedSource
import io.github.amichne.kast.change.intellij.CleanedSourceWrite
import io.github.amichne.kast.change.intellij.writeCleanedSources
import io.github.amichne.kast.change.protocol.liveChangeEvidence
import io.github.amichne.kast.diagnostic.intellij.inspection.FileCleanup
import io.github.amichne.kast.diagnostic.intellij.inspection.FileInspection
import io.github.amichne.kast.diagnostic.intellij.inspection.InspectionPurpose
import io.github.amichne.kast.evidence.contract.EditResolutionStore
import io.github.amichne.kast.evidence.contract.UnfinishedEdits
import io.github.amichne.kast.kernel.OperationOutcome
import io.github.amichne.kast.kernel.ReadLimits
import io.github.amichne.kast.kernel.Refinement
import io.github.amichne.kast.protocol.contract.BoundedProtocolList
import io.github.amichne.kast.protocol.contract.CanonicalOperation
import io.github.amichne.kast.protocol.contract.ChangeCleanupQualification
import io.github.amichne.kast.protocol.contract.ChangeCleanupRejection
import io.github.amichne.kast.protocol.contract.ChangeCleanupResult
import io.github.amichne.kast.protocol.contract.InspectionFileGapReason
import io.github.amichne.kast.protocol.contract.InspectionReadFailure
import io.github.amichne.kast.protocol.contract.InspectionRunRejection
import io.github.amichne.kast.relation.contract.DeclaredCallbackEffects
import io.github.amichne.kast.runtime.hosted.HostedReadClock
import io.github.amichne.kast.runtime.hosted.HostedRequest
import io.github.amichne.kast.runtime.hosted.admitHostedSemanticServices
import io.github.amichne.kast.runtime.hosted.awaitHostedSmartMode
import io.github.amichne.kast.runtime.hosted.hostedProtocolText
import io.github.amichne.kast.runtime.hosted.retryPresemanticIndexing
import io.github.amichne.kast.runtime.hosted.wholeSelectionBudget
import io.github.amichne.kast.workspace.contract.LiveSemanticReadReference
import io.github.amichne.kast.workspace.intellij.read.hosted.HostedPreWriteObservation
import io.github.amichne.kast.workspace.intellij.read.hosted.HostedQueryService
import io.github.amichne.kast.workspace.intellij.read.hosted.HostedReadDeadline
import io.github.amichne.kast.workspace.intellij.read.hosted.HostedSemanticReadContext
import io.github.amichne.kast.workspace.intellij.read.hosted.HostedSemanticReadResult

internal typealias HostedCleanupOutcome =
    OperationOutcome<ChangeCleanupResult, ChangeCleanupQualification, ChangeCleanupRejection>

/**
 * Inspects one selection and writes the edits of its cleanup inspections. The caller holds the mutation permit of the
 * project, so no other edit of this Host can change a file.
 */
internal class HostedCleanup(
    private val project: Project,
    private val query: HostedQueryService,
    private val resolutions: EditResolutionStore,
    private val limits: ReadLimits,
) {
    suspend fun run(request: HostedRequest.CleanUp): HostedCleanupOutcome {
        when (val listed = resolutions.unfinished()) {
            is UnfinishedEdits.Listed ->
                if (listed.edits.isNotEmpty()) return rejected(ChangeCleanupRejection.EarlierEditUnfinished)
            is UnfinishedEdits.Rejected -> return rejected(ChangeCleanupRejection.EditRecordsUnavailable)
        }
        val inspected =
            when (val read = inspect(request)) {
                is Refinement.Refined -> read.value
                is Refinement.Rejected -> return rejected(read.failure)
            }
        return inspected.guard.use { write(inspected) }
    }

    private class InspectedWorkspace(
        val selection: InspectedSelection,
        val reference: LiveSemanticReadReference,
        val guard: HostedPreWriteObservation,
    )

    private suspend fun inspect(
        request: HostedRequest.CleanUp
    ): Refinement<InspectedWorkspace, ChangeCleanupRejection> {
        val deadline = HostedReadDeadline(limits, HostedReadClock::now, wholeSelectionBudget)
        return when (
            val read =
                retryPresemanticIndexing(
                    read = {
                        query.read(
                            endpoint = query.endpoint,
                            root = request.root,
                            executionBudget = wholeSelectionBudget,
                            deadline = deadline,
                        ) { context ->
                            context.inspect(request)
                        }
                    },
                    wait = { awaitHostedSmartMode(project) },
                    deadline = deadline,
                )
        ) {
            is HostedSemanticReadResult.Completed -> read.value
            is HostedSemanticReadResult.Rejected -> {
                log.info("kast_change stage=${read.stage.name} outcome=REJECTED failure=READ_ADMISSION_REJECTED")
                notInspected(InspectionRunRejection.Read(InspectionReadFailure.WORKSPACE_NOT_READY))
            }
        }
    }

    private suspend fun HostedSemanticReadContext.inspect(
        request: HostedRequest.CleanUp
    ): Refinement<InspectedWorkspace, ChangeCleanupRejection> {
        val services =
            when (val admitted = admitHostedSemanticServices(project, this, DeclaredCallbackEffects.None)) {
                is Refinement.Refined -> admitted.value
                is Refinement.Rejected -> return changedDuringInspection()
            }
        val selection =
            when (
                val inspected =
                    HostedInspection(project, services, this)
                        .inspect(request.request.selection, InspectionPurpose.CLEANUP)
            ) {
                is Refinement.Refined -> inspected.value
                is Refinement.Rejected -> return notInspected(inspected.failure)
            }
        return when (val captured = prepareWriteObservation(authority.reference, model)) {
            is Refinement.Refined ->
                Refinement.Refined(InspectedWorkspace(selection, authority.reference, captured.value))
            is Refinement.Rejected -> changedDuringInspection()
        }
    }

    private fun write(inspected: InspectedWorkspace): HostedCleanupOutcome {
        val files = inspected.selection.files.files
        val sources = files.flatMap { it.cleanedSource() }
        val failed =
            when (val written = sources.writeUnder(inspected.guard)) {
                is CleanedSourceWrite.Written -> written.failed
                CleanedSourceWrite.SourceChanged -> return rejected(ChangeCleanupRejection.SourceChanged)
            }
        return cleaned(inspected, files.map { it.afterWrite(failed) })
    }

    private fun List<CleanedSource>.writeUnder(guard: HostedPreWriteObservation): CleanedSourceWrite =
        if (isEmpty()) CleanedSourceWrite.Written(emptySet()) else writeCleanedSources(project, this, guard)

    private fun cleaned(inspected: InspectedWorkspace, files: List<FileInspection>): HostedCleanupOutcome {
        val changed = files.filter { it.cleanedSource().isNotEmpty() }
        val remaining = inspected.selection.report(files)
        val result =
            ChangeCleanupResult(
                changedFiles = bounded(changed.map { hostedProtocolText(it.path.toString()) }),
                applied = bounded(changed.flatMap { it.applied() }),
                remaining = remaining,
            )
        val evidence = liveChangeEvidence(CanonicalOperation.CHANGE_CLEANUP, inspected.reference, result)
        log.info("kast_change stage=CLEANUP outcome=WRITTEN files=${changed.size}")
        return if (remaining.gaps.isEmpty()) OperationOutcome.Complete(evidence)
        else OperationOutcome.Qualified(evidence, ChangeCleanupQualification.INSPECTION_INCOMPLETE)
    }

    private fun rejected(reason: ChangeCleanupRejection): HostedCleanupOutcome {
        log.info("kast_change stage=CLEANUP outcome=REJECTED reason=${reason::class.simpleName}")
        return OperationOutcome.Rejected(reason)
    }

    private companion object {
        val log: Logger = Logger.getInstance(HostedCleanup::class.java)
    }
}

private fun notInspected(cause: InspectionRunRejection): Refinement.Rejected<ChangeCleanupRejection> =
    Refinement.Rejected(ChangeCleanupRejection.Inspection(cause))

private fun changedDuringInspection(): Refinement.Rejected<ChangeCleanupRejection> =
    notInspected(InspectionRunRejection.Read(InspectionReadFailure.WORKSPACE_CHANGED))

private fun FileInspection.cleanup(): FileCleanup =
    when (this) {
        is FileInspection.Inspected -> cleanup
        is FileInspection.NotInspected -> FileCleanup.None
    }

private fun FileInspection.cleanedSource(): List<CleanedSource> =
    when (val edited = cleanup()) {
        FileCleanup.None -> emptyList()
        is FileCleanup.Edited -> listOf(CleanedSource(path, edited.inspected, edited.cleaned))
    }

private fun FileInspection.applied() =
    when (val edited = cleanup()) {
        FileCleanup.None -> emptyList()
        is FileCleanup.Edited -> edited.applied
    }

private fun FileInspection.afterWrite(failed: Set<java.nio.file.Path>): FileInspection =
    when (this) {
        is FileInspection.NotInspected -> this
        is FileInspection.Inspected -> if (path in failed) notCleaned(InspectionFileGapReason.WRITE_FAILED) else this
    }

/** The inspection already limits its problems to what one answer holds. */
private fun <Value> bounded(values: List<Value>): BoundedProtocolList<Value> =
    when (val created = BoundedProtocolList.create(values)) {
        is Refinement.Refined -> created.value
        is Refinement.Rejected -> error("A cleanup has more problems than one answer holds: ${created.failure}")
    }
