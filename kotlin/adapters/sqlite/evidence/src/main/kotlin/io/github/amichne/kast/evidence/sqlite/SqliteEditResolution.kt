package io.github.amichne.kast.evidence.sqlite

import io.github.amichne.kast.evidence.contract.EditCheckpoint
import io.github.amichne.kast.evidence.contract.EditResolution
import io.github.amichne.kast.evidence.contract.MutationPlanBinding
import io.github.amichne.kast.evidence.contract.MutationRecoveryEvidenceFailure
import io.github.amichne.kast.evidence.contract.MutationRecoveryLoadResult
import io.github.amichne.kast.kernel.Refinement
import java.security.MessageDigest
import java.sql.Connection
import java.sql.ResultSet
import java.util.HexFormat

internal const val EDIT_RESOLUTION_TABLE_NAME = "mutation_recovery_resolution"

/** Created only when the first edit is resolved. Old stores retain their exact schema. */
internal const val EDIT_RESOLUTION_SCHEMA =
    """CREATE TABLE IF NOT EXISTS mutation_recovery_resolution (
        identity TEXT PRIMARY KEY NOT NULL REFERENCES live_change_attempt(identity),
        resolution TEXT NOT NULL CHECK(resolution IN (
            'NOT_WRITTEN', 'ORIGINAL_PRESENT', 'ORIGINAL_WRITTEN', 'CONTENT_KEPT'
        )),
        checkpoint_sha256 TEXT NOT NULL CHECK(length(checkpoint_sha256) = 64)
    ) WITHOUT ROWID"""

internal fun Connection.persistResolution(
    binding: MutationPlanBinding,
    checkpoint: EditCheckpoint,
    resolution: EditResolution,
): Refinement<Unit, MutationRecoveryEvidenceFailure> {
    autoCommit = false
    val current =
        when (val observed = editCheckpoint(binding)) {
            is Refinement.Refined -> observed.value
            is Refinement.Rejected -> {
                rollback()
                return observed
            }
        }
    if (current != checkpoint) {
        rollback()
        return Refinement.Rejected(MutationRecoveryEvidenceFailure.PRIOR_STATE_MISMATCH)
    }
    createStatement().use { it.execute(EDIT_RESOLUTION_SCHEMA) }
    prepareStatement(
            "INSERT OR REPLACE INTO mutation_recovery_resolution(identity, resolution, checkpoint_sha256) " +
                "VALUES (?, ?, ?)"
        )
        .use { statement ->
            listOf(planSpelling(binding), resolution.name, resolutionDigest(binding, checkpoint, resolution))
                .forEachIndexed { index, value -> statement.setString(index + 1, value) }
            statement.executeUpdate()
        }
    commit()
    return Refinement.Refined(Unit)
}

/**
 * The edits whose resolution still describes the current journal state. A resolution of an earlier state is void, so
 * the journal alone decides about that edit. The caller owns the read transaction.
 */
internal fun Connection.resolvedEdits(): Refinement<Set<MutationPlanBinding>, MutationRecoveryEvidenceFailure> {
    if (!hasMutationTable(EDIT_RESOLUTION_TABLE_NAME)) return Refinement.Refined(emptySet())
    return createStatement().use { statement ->
        statement.executeQuery("SELECT identity, resolution, checkpoint_sha256 FROM mutation_recovery_resolution").use {
            readResolutions(it)
        }
    }
}

private fun Connection.readResolutions(
    rows: ResultSet
): Refinement<Set<MutationPlanBinding>, MutationRecoveryEvidenceFailure> {
    val resolved = mutableSetOf<MutationPlanBinding>()
    while (rows.next()) {
        val binding =
            when (val parsed = attemptBinding(rows.getString("identity"))) {
                is Refinement.Refined -> parsed.value
                is Refinement.Rejected -> return parsed
            }
        when (val stored = readResolution(binding, rows)) {
            is Refinement.Refined ->
                when (stored.value) {
                    is StoredResolution.Current -> resolved += binding
                    StoredResolution.None -> Unit
                }
            is Refinement.Rejected -> return stored
        }
    }
    return Refinement.Refined(resolved)
}

internal sealed interface StoredResolution {
    /** No resolution, or one of an earlier journal state. */
    data object None : StoredResolution

    data class Current(val resolution: EditResolution) : StoredResolution
}

/** Reads the resolution of one edit, so a damaged record of another edit does not matter. */
internal fun Connection.storedResolution(
    binding: MutationPlanBinding
): Refinement<StoredResolution, MutationRecoveryEvidenceFailure> {
    if (!hasMutationTable(EDIT_RESOLUTION_TABLE_NAME)) return Refinement.Refined(StoredResolution.None)
    return prepareStatement(
            "SELECT resolution, checkpoint_sha256 FROM mutation_recovery_resolution WHERE identity = ?"
        )
        .use { statement ->
            statement.setString(1, planSpelling(binding))
            statement.executeQuery().use { rows ->
                if (rows.next()) readResolution(binding, rows) else Refinement.Refined(StoredResolution.None)
            }
        }
}

private fun Connection.readResolution(
    binding: MutationPlanBinding,
    row: ResultSet,
): Refinement<StoredResolution, MutationRecoveryEvidenceFailure> {
    val resolution =
        EditResolution.entries.singleOrNull { it.name == row.getString("resolution") }
            ?: return Refinement.Rejected(MutationRecoveryEvidenceFailure.CORRUPT_RECORD)
    return when (val observed = editCheckpoint(binding)) {
        is Refinement.Refined ->
            Refinement.Refined(
                if (row.getString("checkpoint_sha256") == resolutionDigest(binding, observed.value, resolution))
                    StoredResolution.Current(resolution)
                else StoredResolution.None
            )
        is Refinement.Rejected -> observed
    }
}

private fun Connection.editCheckpoint(
    binding: MutationPlanBinding
): Refinement<EditCheckpoint, MutationRecoveryEvidenceFailure> =
    when (val loaded = loadMutationRecovery(binding)) {
        is MutationRecoveryLoadResult.Absent -> Refinement.Refined(EditCheckpoint.Claimed)
        is MutationRecoveryLoadResult.Found -> Refinement.Refined(EditCheckpoint.Recorded(loaded.record.digest))
        is MutationRecoveryLoadResult.Rejected -> Refinement.Rejected(loaded.failure)
    }

private fun resolutionDigest(
    binding: MutationPlanBinding,
    checkpoint: EditCheckpoint,
    resolution: EditResolution,
): String {
    val stage =
        when (checkpoint) {
            EditCheckpoint.Claimed -> "claimed"
            is EditCheckpoint.Recorded -> "recorded:${checkpoint.digest.value}"
        }
    val canonical = "resolution:v1:${planSpelling(binding)}:$stage:${resolution.name}"
    return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(canonical.toByteArray()))
}

private fun planSpelling(binding: MutationPlanBinding): String = "plan:${binding.value}"

/** Attempts are stored under the spelling of their plan, `plan:` and the binding of the journal. */
internal fun attemptBinding(identity: String): Refinement<MutationPlanBinding, MutationRecoveryEvidenceFailure> {
    val corrupt = Refinement.Rejected(MutationRecoveryEvidenceFailure.CORRUPT_RECORD)
    if (!identity.startsWith("plan:")) return corrupt
    return when (val parsed = MutationPlanBinding.parse(identity.removePrefix("plan:"))) {
        is Refinement.Refined -> parsed
        is Refinement.Rejected -> corrupt
    }
}
