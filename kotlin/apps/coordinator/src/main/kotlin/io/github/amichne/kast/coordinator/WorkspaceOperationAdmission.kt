package io.github.amichne.kast.coordinator

import io.github.amichne.kast.coordinator.query.PublicToolCanonical
import io.github.amichne.kast.protocol.contract.ModelBinding
import io.github.amichne.kast.protocol.contract.modelBinding

/** Which Host can execute an operation, and if that Host can import a newer Gradle model for it. */
enum class WorkspaceOperationAdmission {
    /** Any Host, also a new one, with the newest model. */
    PREPARE,

    /** Only the running Host, because it issued the reference. It can import a newer model and find it again. */
    RUNNING_HOST,

    /** Only the model that granted the authority, so no import can help. */
    EXISTING_AUTHORITY,
}

fun DaemonOperationCall.workspaceAdmission(): WorkspaceOperationAdmission =
    when (this) {
        is DaemonOperationCall.Canonical ->
            when (read) {
                is DaemonCanonicalRead.SourceRead -> read.request.modelBinding().workspaceAdmission()
                // None of these reads uses an issued authority. Each one binds names against the current model.
                DaemonCanonicalRead.DeclaredEffectsCheck,
                is DaemonCanonicalRead.CallReplacementPlan,
                is DaemonCanonicalRead.InspectionRun -> WorkspaceOperationAdmission.PREPARE
            }
        is DaemonOperationCall.Change ->
            when (action) {
                is DaemonChangeAction.Plan -> WorkspaceOperationAdmission.RUNNING_HOST
                is DaemonChangeAction.Apply,
                is DaemonChangeAction.Recover -> WorkspaceOperationAdmission.EXISTING_AUTHORITY
                // The Host that started the edit is usually gone. The durable record authorizes the restore.
                is DaemonChangeAction.Restore,
                // A cleanup inspects the current model itself, so it needs no authority of an earlier answer.
                is DaemonChangeAction.Cleanup -> WorkspaceOperationAdmission.PREPARE
            }
        DaemonOperationCall.WorkspaceStatus,
        DaemonOperationCall.PrepareWorkspace -> WorkspaceOperationAdmission.PREPARE
        is DaemonOperationCall.PublicTool -> tool.canonical.workspaceAdmission()
    }

fun PublicToolCanonical.workspaceAdmission(): WorkspaceOperationAdmission =
    when (this) {
        is PublicToolCanonical.Source -> request.modelBinding().workspaceAdmission()
        is PublicToolCanonical.Change -> WorkspaceOperationAdmission.EXISTING_AUTHORITY
        is PublicToolCanonical.Diagnostics -> WorkspaceOperationAdmission.PREPARE
        is PublicToolCanonical.Query -> request.modelBinding().workspaceAdmission()
    }

private fun ModelBinding.workspaceAdmission(): WorkspaceOperationAdmission =
    when (this) {
        ModelBinding.NAMED_SUBJECT -> WorkspaceOperationAdmission.PREPARE
        ModelBinding.EXACT_REFERENCE -> WorkspaceOperationAdmission.RUNNING_HOST
        ModelBinding.RETAINED_PART,
        ModelBinding.EARLIER_ANSWER -> WorkspaceOperationAdmission.EXISTING_AUTHORITY
    }
