package io.github.amichne.kast.evidence.sqlite

import io.github.amichne.kast.change.apply.MutationPathSyntax
import io.github.amichne.kast.change.contract.LiveChangePlanLookup
import io.github.amichne.kast.evidence.contract.HostedWorkspaceStateLocation
import io.github.amichne.kast.evidence.contract.KastUserStateRoot
import io.github.amichne.kast.evidence.contract.MutationPlanBinding
import io.github.amichne.kast.evidence.contract.UnfinishedEdits
import io.github.amichne.kast.kernel.Refinement
import io.github.amichne.kast.workspace.contract.CanonicalWorkspaceRoot
import java.nio.file.Files
import java.nio.file.LinkOption.NOFOLLOW_LINKS
import java.nio.file.Path
import java.sql.Connection

/** One started edit without an end: the identity of its plan, and the absolute path of the file that it changes. */
data class UnfinishedEditSource(val edit: String, val file: String)

sealed interface UnfinishedEditInspection {
    data class Listed(val edits: List<UnfinishedEditSource>) : UnfinishedEditInspection

    data class Rejected(val failure: SqliteMutationStateInspectionFailure) : UnfinishedEditInspection
}

/**
 * Names the unfinished edits of [workspace] without its Host. [userState] is the `.kast` directory in the home of that
 * Host. Like the settlement inspection, this creates no state and checkpoints nothing. Unlike it, this reads WAL
 * content, because a Host that stops during a save can leave one.
 */
fun inspectUnfinishedEdits(userState: Path, workspace: Path): UnfinishedEditInspection =
    when (val database = mutationDatabase(userState, workspace)) {
        is Refinement.Refined -> inspectUnfinishedEdits(database.value)
        is Refinement.Rejected -> UnfinishedEditInspection.Rejected(database.failure)
    }

private fun mutationDatabase(
    userState: Path,
    workspace: Path,
): Refinement<Path, SqliteMutationStateInspectionFailure> {
    val rejected = Refinement.Rejected(SqliteMutationStateInspectionFailure.PATH_REJECTED)
    val state =
        when (val parsed = KastUserStateRoot.parse(userState.toString())) {
            is Refinement.Refined -> parsed.value
            is Refinement.Rejected -> return rejected
        }
    val root =
        when (val admitted = CanonicalWorkspaceRoot.fromCanonicalPath(workspace)) {
            is Refinement.Refined -> admitted.value
            is Refinement.Rejected -> return rejected
        }
    return when (val location = HostedWorkspaceStateLocation.locate(state, root)) {
        is Refinement.Refined ->
            Refinement.Refined(userState.fileSystem.getPath(location.value.mutationDatabase.valueAtSqliteBoundary()))
        is Refinement.Rejected -> rejected
    }
}

internal fun inspectUnfinishedEdits(database: Path): UnfinishedEditInspection =
    inspectStorage(UnfinishedEditInspection::Rejected) {
        if (Files.exists(database, NOFOLLOW_LINKS)) readUnfinishedEdits(database)
        else UnfinishedEditInspection.Listed(emptyList())
    }

private fun readUnfinishedEdits(database: Path): UnfinishedEditInspection {
    val workspaceDigest = inspectDatabasePath(database)
    return readDatabase(database, storedWal(database)) { connection ->
        when (val unfinished = connection.unfinishedEdits(MutationPathSyntax(database.fileSystem))) {
            is UnfinishedEdits.Listed ->
                UnfinishedEditInspection.Listed(
                    unfinished.edits.map { connection.unfinishedSource(it, workspaceDigest) }
                )
            is UnfinishedEdits.Rejected -> reject(SqliteMutationStateInspectionFailure.RECORD_REJECTED)
        }
    }
}

private fun Connection.unfinishedSource(binding: MutationPlanBinding, workspaceDigest: String): UnfinishedEditSource {
    val identity = planIdentity("plan:${binding.value}")
    return when (val loaded = loadLiveChangePlan(identity)) {
        is LiveChangePlanLookup.Found -> {
            inspectWorkspace(loaded.plan, workspaceDigest)
            UnfinishedEditSource(identity.value, loaded.plan.target.file.path.value)
        }
        LiveChangePlanLookup.Missing,
        is LiveChangePlanLookup.Rejected -> reject(SqliteMutationStateInspectionFailure.RECORD_REJECTED)
    }
}
