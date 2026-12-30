package io.github.amichne.kast.coordinator

import io.github.amichne.kast.coordinator.query.PublicToolCanonical
import io.github.amichne.kast.protocol.contract.QueryFromDocument
import io.github.amichne.kast.protocol.contract.QueryRunRequest

/** Restoring issued authority must never reload the model that granted it. */
enum class WorkspaceOperationAdmission {
    PREPARE,
    EXISTING_AUTHORITY,
}

fun DaemonOperationCall.workspaceAdmission(): WorkspaceOperationAdmission =
    when (this) {
        is DaemonOperationCall.Canonical ->
            when (read) {
                is DaemonCanonicalRead.SourceRead -> WorkspaceOperationAdmission.EXISTING_AUTHORITY
                // None of these reads uses an issued authority. Each one binds names against the current model.
                DaemonCanonicalRead.DeclaredEffectsCheck,
                is DaemonCanonicalRead.CallReplacementPlan,
                is DaemonCanonicalRead.InspectionRun -> WorkspaceOperationAdmission.PREPARE
            }
        is DaemonOperationCall.Change ->
            when (action) {
                is DaemonChangeAction.Plan,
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
        is PublicToolCanonical.Source,
        is PublicToolCanonical.Change -> WorkspaceOperationAdmission.EXISTING_AUTHORITY
        is PublicToolCanonical.Diagnostics -> WorkspaceOperationAdmission.PREPARE
        is PublicToolCanonical.Query -> request.workspaceAdmission()
    }

private fun QueryRunRequest.workspaceAdmission(): WorkspaceOperationAdmission =
    when (this) {
        is QueryRunRequest.ReadResult,
        is QueryRunRequest.Resume -> WorkspaceOperationAdmission.EXISTING_AUTHORITY
        is QueryRunRequest.Run -> from.workspaceAdmission()
    }

private fun QueryFromDocument.workspaceAdmission(): WorkspaceOperationAdmission =
    when (this) {
        is QueryFromDocument.References,
        is QueryFromDocument.Result,
        is QueryFromDocument.Impact -> WorkspaceOperationAdmission.EXISTING_AUTHORITY
        is QueryFromDocument.Symbols,
        is QueryFromDocument.TextWord,
        is QueryFromDocument.Library,
        is QueryFromDocument.DeclarationKey,
        is QueryFromDocument.Location -> WorkspaceOperationAdmission.PREPARE
    }
