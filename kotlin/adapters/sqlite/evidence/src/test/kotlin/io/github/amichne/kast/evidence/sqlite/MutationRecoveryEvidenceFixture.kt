package io.github.amichne.kast.evidence.sqlite

import io.github.amichne.kast.evidence.contract.AppliedRecoveryWriteSet
import io.github.amichne.kast.evidence.contract.MutationDatabaseLocation
import io.github.amichne.kast.evidence.contract.MutationPlanBinding
import io.github.amichne.kast.evidence.contract.MutationRecoveryEvidenceStore
import io.github.amichne.kast.evidence.contract.MutationRecoveryPersistResult
import io.github.amichne.kast.evidence.contract.MutationRecoveryPreparation
import io.github.amichne.kast.evidence.contract.MutationRecoveryRecord
import io.github.amichne.kast.evidence.contract.PlannedRecoveryWrite
import io.github.amichne.kast.evidence.contract.RecoveryPreimage
import io.github.amichne.kast.evidence.contract.RecoveryRequirement
import io.github.amichne.kast.evidence.contract.RecoverySourcePath
import io.github.amichne.kast.kernel.Refinement
import java.nio.charset.StandardCharsets

internal class MutationRecoveryEvidenceFixture(discriminator: Char = 'a') {
    val binding = MutationPlanBinding.parse(discriminator.toString().repeat(64)).refined()
    val source = RecoverySourcePath.parse("/workspace/app/src/main/kotlin/sample/Service.kt").refined()
    val preimage = RecoveryPreimage.fromBoundary("package sample\nclass Service".toByteArray(StandardCharsets.UTF_8))
    val preparation =
        MutationRecoveryPreparation.admit(
                binding,
                listOf(PlannedRecoveryWrite(source, preimage)),
            )
            .refined()
    val prepared = MutationRecoveryRecord.prepare(preparation)
    val writeSet =
        AppliedRecoveryWriteSet.admit(
                preparation.plannedWrites,
                listOf(source),
            )
            .refined()
    val applied = MutationRecoveryRecord.recordApplied(prepared, writeSet).refined()
    val intent = MutationRecoveryRecord.reserveRollback(applied)
    val rolledBack = MutationRecoveryRecord.rolledBack(intent)
    val recoveryRequired =
        MutationRecoveryRecord.recoveryRequired(
            intent,
            RecoveryRequirement.ROLLBACK_REJECTED,
        )
}

/** Reserves and resolves a rollback in the order the recovery service uses, failing the test on any rejection. */
internal fun MutationRecoveryEvidenceStore.recordRollback(
    applied: MutationRecoveryRecord.AppliedWritesDurable,
    terminal: (MutationRecoveryRecord.RollbackIntentDurable) -> MutationRecoveryRecord.Terminal =
        MutationRecoveryRecord::rolledBack,
): MutationRecoveryRecord.Terminal {
    val intent = MutationRecoveryRecord.reserveRollback(applied)
    val reserved = reserveRollback(intent)
    check(reserved is MutationRecoveryPersistResult.Durable) { "Reservation rejected: $reserved" }
    val record = terminal(intent)
    val recorded = recordTerminal(intent, record)
    check(recorded is MutationRecoveryPersistResult.Durable) { "Terminal rejected: $recorded" }
    return record
}

internal fun <Strong, Failure> Refinement<Strong, Failure>.refined(): Strong =
    when (this) {
        is Refinement.Refined -> value
        is Refinement.Rejected -> error(failure.toString())
    }

/** Opens the recovery database at [location] through the same path admission that the Host uses. */
internal fun initializedConnections(location: MutationDatabaseLocation): InitializedSqliteMutationRecoveryConnections {
    val path = admitHostedDatabasePath(location.valueAtSqliteBoundary()).refined()
    return SqliteMutationRecoveryConnections(SqliteMutationRecoveryDatabase.admit(path).refined()).initialize()
}
