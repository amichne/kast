package io.github.amichne.kast.change.recovery

import io.github.amichne.kast.evidence.contract.MutationRecoveryEvidenceFailure
import io.github.amichne.kast.evidence.contract.MutationRecoveryEvidenceStore
import io.github.amichne.kast.evidence.contract.MutationRecoveryPersistResult
import io.github.amichne.kast.evidence.contract.MutationRecoveryRecord
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test

/** A resumed reservation is restored only by the owner that holds it, so two owners never both act on one source. */
class RollbackClaimTest {
    @Test
    fun `a resumed reservation is claimed before the source is touched`() {
        val inner = InMemoryMutationRecoveryEvidenceStore()
        val events = mutableListOf<String>()
        val store =
            object : MutationRecoveryEvidenceStore by inner {
                override fun claimRollback(record: MutationRecoveryRecord.RollbackIntentDurable) =
                    inner.claimRollback(record).also { events += "claim" }

                override fun <Record : MutationRecoveryRecord.Terminal> recordTerminal(
                    prior: MutationRecoveryRecord.RollbackIntentDurable,
                    record: Record,
                ): MutationRecoveryPersistResult<Record> =
                    inner.recordTerminal(prior, record).also { events += "terminal" }
            }
        val service = AddDeclarationRecoveryService(store)
        val intent = unresolved(inner, service)

        val _ =
            service.recover(intent.binding) {
                events += "restore"
                AddDeclarationRollbackResult.RolledBack
            }

        assertEquals(listOf("claim", "restore", "terminal"), events)
        assertEquals(MutationRecoveryRecord.rolledBack(intent).digest, inner.current().digest)
    }

    @Test
    fun `a refused claim leaves the source and the reservation to their holder`() {
        val refusals =
            mapOf(
                MutationRecoveryEvidenceFailure.RESERVATION_HELD to
                    UndurableRecoveryRequirement.ROLLBACK_RESERVATION_HELD,
                MutationRecoveryEvidenceFailure.STORAGE_UNAVAILABLE to
                    UndurableRecoveryRequirement.ROLLBACK_CLAIM_FAILED,
                MutationRecoveryEvidenceFailure.CORRUPT_RECORD to UndurableRecoveryRequirement.EVIDENCE_CORRUPT,
            )
        for ((failure, requirement) in refusals) {
            val inner = InMemoryMutationRecoveryEvidenceStore()
            val store =
                object : MutationRecoveryEvidenceStore by inner {
                    override fun claimRollback(record: MutationRecoveryRecord.RollbackIntentDurable) =
                        MutationRecoveryPersistResult.Rejected(failure)
                }
            val service = AddDeclarationRecoveryService(store)
            val intent = unresolved(inner, service)

            val outcome = service.recover(intent.binding) { error("Only the reservation holder restores the source") }

            assertEquals(
                AddDeclarationRecoveryOutcome.RecoveryRequired(
                    RecoveryRequiredEvidence.Undurable(intent.binding, requirement)
                ),
                outcome,
                failure.name,
            )
            assertEquals(intent.digest, inner.current().digest)
        }
    }

    /** An earlier owner reserved the rollback and stopped before it recorded a terminal outcome. */
    private fun unresolved(
        inner: InMemoryMutationRecoveryEvidenceStore,
        service: AddDeclarationRecoveryService,
    ): MutationRecoveryRecord.RollbackIntentDurable {
        val applied = service.recordApplied(service.prepare(request()).prepared()).recorded()
        val intent = MutationRecoveryRecord.reserveRollback(applied.record)
        assertEquals(MutationRecoveryPersistResult.Durable(intent), inner.reserveRollback(intent))
        return intent
    }
}
