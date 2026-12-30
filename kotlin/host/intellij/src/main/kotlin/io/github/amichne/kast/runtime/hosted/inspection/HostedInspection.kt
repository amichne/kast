package io.github.amichne.kast.runtime.hosted.inspection

import com.intellij.openapi.project.Project
import com.intellij.project.stateStore
import io.github.amichne.kast.diagnostic.contract.DiagnosticScopeQuery
import io.github.amichne.kast.diagnostic.intellij.inspection.FileInspection
import io.github.amichne.kast.diagnostic.intellij.inspection.InspectedFiles
import io.github.amichne.kast.diagnostic.intellij.inspection.InspectionProfileSelection
import io.github.amichne.kast.diagnostic.intellij.inspection.InspectionPurpose
import io.github.amichne.kast.diagnostic.intellij.inspection.IntellijInspections
import io.github.amichne.kast.diagnostic.intellij.inspection.inspectionRejection
import io.github.amichne.kast.diagnostic.intellij.inspection.kotlinFiles
import io.github.amichne.kast.diagnostic.intellij.inspection.loadCommittedScopes
import io.github.amichne.kast.kernel.EvidenceEnvelope
import io.github.amichne.kast.kernel.OperationOutcome
import io.github.amichne.kast.kernel.Refinement
import io.github.amichne.kast.protocol.contract.CanonicalOperation
import io.github.amichne.kast.protocol.contract.InspectionReadFailure
import io.github.amichne.kast.protocol.contract.InspectionRunQualification
import io.github.amichne.kast.protocol.contract.InspectionRunRejection
import io.github.amichne.kast.protocol.contract.InspectionRunRequest
import io.github.amichne.kast.protocol.contract.InspectionRunResult
import io.github.amichne.kast.protocol.contract.InspectionSelectionDocument
import io.github.amichne.kast.protocol.contract.ProtocolText
import io.github.amichne.kast.protocol.wire.CanonicalOperationWireBindings
import io.github.amichne.kast.query.protocol.evidenceBasis
import io.github.amichne.kast.runtime.hosted.HostedResponse
import io.github.amichne.kast.runtime.hosted.HostedSemanticServices
import io.github.amichne.kast.runtime.hosted.hostedProtocolText
import io.github.amichne.kast.runtime.hosted.lifecycle.ManagedHeadlessHost
import io.github.amichne.kast.workspace.contract.SemanticReadValidation
import io.github.amichne.kast.workspace.intellij.read.hosted.HostedSemanticReadContext

/** The answer of every selected file, and the source of the workspace that no index has. */
internal class InspectedSelection(val files: InspectedFiles, private val unimportedRoots: List<ProtocolText>) {
    fun report(files: List<FileInspection> = this.files.files): InspectionRunResult =
        this.files.report(files, unimportedRoots)
}

/** Reads one selection. It reaches no writer, so no file can change. */
internal class HostedInspection(
    private val project: Project,
    private val services: HostedSemanticServices,
    private val context: HostedSemanticReadContext,
) {
    suspend fun inspect(
        selection: InspectionSelectionDocument,
        purpose: InspectionPurpose,
    ): Refinement<InspectedSelection, InspectionRunRejection> {
        val workspace = project.stateStore.projectBasePath
        // An IDE that a person uses reads the shared scopes itself and can hold changes that are not saved.
        if (ManagedHeadlessHost.current() != null) loadCommittedScopes(project, workspace)
        val profile =
            when (val admitted = InspectionProfileSelection.admit(selection.profile, project)) {
                is Refinement.Refined -> admitted.value
                is Refinement.Rejected -> return Refinement.Rejected(InspectionRunRejection.Profile(admitted.failure))
            }
        val scope =
            when (val parsed = DiagnosticScopeQuery.parse(context.authority, selection.path.value)) {
                is Refinement.Refined -> parsed.value
                is Refinement.Rejected -> return parsed.failure.inspectionRejection()
            }
        val files =
            when (val listed = services.diagnosticPorts.enumeration.kotlinFiles(scope, context.limits, workspace)) {
                is Refinement.Refined -> listed.value
                is Refinement.Rejected -> return listed
            }
        val roots = services.diagnosticCoverage.cover().unimportedRoots().map { hostedProtocolText(it.value) }
        val inspected = IntellijInspections(project, context.limits).inspect(files, profile, purpose)
        return if (context.validation.validate(context.authority) == SemanticReadValidation.CURRENT)
            Refinement.Refined(InspectedSelection(inspected, roots))
        else Refinement.Rejected(InspectionRunRejection.Read(InspectionReadFailure.WORKSPACE_CHANGED))
    }
}

internal suspend fun runHostedInspection(
    project: Project,
    services: HostedSemanticServices,
    context: HostedSemanticReadContext,
    request: InspectionRunRequest,
): HostedResponse =
    HostedResponse.Canonical.encode(
        CanonicalOperationWireBindings.inspectionRun,
        when (
            val inspected =
                HostedInspection(project, services, context).inspect(request.selection, InspectionPurpose.REPORT)
        ) {
            is Refinement.Refined -> reported(inspected.value.report(), context)
            is Refinement.Rejected -> OperationOutcome.Rejected(inspected.failure)
        },
        context.limits,
    )

/** Only an answer without a gap is complete. */
private fun reported(
    result: InspectionRunResult,
    context: HostedSemanticReadContext,
): OperationOutcome<InspectionRunResult, InspectionRunQualification, InspectionRunRejection> {
    val evidence = EvidenceEnvelope(CanonicalOperation.INSPECTION_RUN.id, context.authority.evidenceBasis(), result)
    return if (result.gaps.isEmpty()) OperationOutcome.Complete(evidence)
    else OperationOutcome.Qualified(evidence, InspectionRunQualification.INSPECTION_INCOMPLETE)
}
