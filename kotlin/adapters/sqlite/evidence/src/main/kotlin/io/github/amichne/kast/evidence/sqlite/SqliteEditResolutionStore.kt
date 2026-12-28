package io.github.amichne.kast.evidence.sqlite

import io.github.amichne.kast.evidence.contract.EditCheckpoint
import io.github.amichne.kast.evidence.contract.EditResolution
import io.github.amichne.kast.evidence.contract.EditResolutionStore
import io.github.amichne.kast.evidence.contract.MutationPlanBinding
import io.github.amichne.kast.evidence.contract.MutationRecoveryEvidenceFailure
import io.github.amichne.kast.evidence.contract.StartedEditState
import io.github.amichne.kast.evidence.contract.UnfinishedEdits
import io.github.amichne.kast.kernel.Refinement
import java.sql.SQLException

/** Reads and ends started edits in the database that the recovery journal writes. */
internal class SqliteEditResolutionStore(private val connections: InitializedSqliteMutationRecoveryConnections) :
    EditResolutionStore {
    override fun unfinished(): UnfinishedEdits =
        try {
            connections.use { connection ->
                connection.autoCommit = false
                connection.unfinishedEdits(connections.paths)
            }
        } catch (_: SQLException) {
            UnfinishedEdits.Rejected(MutationRecoveryEvidenceFailure.STORAGE_UNAVAILABLE)
        }

    override fun stateOf(binding: MutationPlanBinding): StartedEditState =
        try {
            connections.use { connection ->
                connection.autoCommit = false
                connection.startedEditState(binding, connections.paths)
            }
        } catch (_: SQLException) {
            StartedEditState.Rejected(MutationRecoveryEvidenceFailure.STORAGE_UNAVAILABLE)
        }

    override fun resolve(
        binding: MutationPlanBinding,
        checkpoint: EditCheckpoint,
        resolution: EditResolution,
    ): Refinement<Unit, MutationRecoveryEvidenceFailure> =
        try {
            connections.use { it.persistResolution(binding, checkpoint, resolution) }
        } catch (_: SQLException) {
            Refinement.Rejected(MutationRecoveryEvidenceFailure.STORAGE_UNAVAILABLE)
        }
}
