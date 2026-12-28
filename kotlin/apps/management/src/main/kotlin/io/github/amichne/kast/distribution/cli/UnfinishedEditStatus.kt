package io.github.amichne.kast.distribution.cli

import io.github.amichne.kast.evidence.sqlite.UnfinishedEditInspection
import io.github.amichne.kast.evidence.sqlite.inspectUnfinishedEdits
import io.github.amichne.kast.protocol.contract.editRestoreCommand
import java.nio.file.Path
import kotlinx.serialization.Serializable

/** A started edit without an end. An edit that runs now has none either. */
@Serializable internal data class UnfinishedEditStatus(val edit: String, val file: String, val command: String)

/** Reads the edit records of one workspace. The Host does not have to run, and this creates no state. */
internal fun unfinishedEdits(home: Path, workspace: Path): Observation<List<UnfinishedEditStatus>> =
    when (val inspected = inspectUnfinishedEdits(home.resolve(".kast"), workspace)) {
        is UnfinishedEditInspection.Rejected -> Observation.unavailable(inspected.failure.name)
        is UnfinishedEditInspection.Listed ->
            Observation.verified(
                inspected.edits.map {
                    UnfinishedEditStatus(it.edit, it.file, editRestoreCommand(workspace.toString()))
                }
            )
    }

/** A running Host does not stop with such an edit. A stopped Host blocks nothing, because the records stay. */
internal fun unfinishedEditKeepsHost(container: AdmittedContainer): Boolean =
    !unfinishedEdits(container.home, container.workspace).value.isNullOrEmpty() &&
        readWorkspaceApplicationHost(container).observation.value != null

/** No line for a workspace without such an edit. */
internal fun unfinishedEditLines(workspace: ManagedWorkspaceStatus.Recorded): List<String> =
    workspace.unfinishedEdits.value?.map {
        "Unfinished edit: ${it.file}. If no edit runs now, end it with: ${it.command}"
    } ?: listOf("Unfinished edits: ${couldNotTell(workspace.unfinishedEdits.reason)}")
