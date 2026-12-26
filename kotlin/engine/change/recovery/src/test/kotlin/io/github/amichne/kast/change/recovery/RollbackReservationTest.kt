package io.github.amichne.kast.change.recovery

import io.github.amichne.kast.evidence.contract.MutationRecoveryEvidenceFailure
import io.github.amichne.kast.evidence.contract.MutationRecoveryEvidenceStore
import io.github.amichne.kast.evidence.contract.MutationRecoveryPersistResult
import io.github.amichne.kast.evidence.contract.MutationRecoveryRecord
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertInstanceOf
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

/**
 * A source is restored only under a durable reservation, and a lost terminal record never restores the applied claim.
 */
class RollbackReservationTest {
    @Test
    fun `the source is restored only after a rollback intent is durable`() {
        val store = InMemoryMutationRecoveryEvidenceStore()
        val service = AddDeclarationRecoveryService(store)
        val applied = service.recordApplied(service.prepare(request()).prepared()).recorded()
        val outcome =
            service.recover(applied.record.binding) { intent ->
                assertTrue(
                    store.current() !is MutationRecoveryRecord.AppliedWritesDurable,
                    "Rollback ran while the journal still claimed the applied write",
                )
                assertEquals(intent.digest, store.current().digest)
                assertEquals(applied.record.digest, intent.applied.digest)
                AddDeclarationRollbackResult.RolledBack
            }
        val rolledBack = assertInstanceOf(AddDeclarationRecoveryOutcome.RolledBack::class.java, outcome).record
        assertEquals(applied.record.digest, rolledBack.priorDigest)
        assertEquals(rolledBack.digest, store.current().digest)
    }

    @Test
    fun `a lost terminal record after restoration never leaves the applied claim`() {
        val inner = InMemoryMutationRecoveryEvidenceStore()
        val store =
            object : MutationRecoveryEvidenceStore by inner {
                override fun <Record : MutationRecoveryRecord.Terminal> recordTerminal(
                    prior: MutationRecoveryRecord.RollbackIntentDurable,
                    record: Record,
                ): MutationRecoveryPersistResult<Record> =
                    MutationRecoveryPersistResult.Rejected(MutationRecoveryEvidenceFailure.STORAGE_UNAVAILABLE)
            }
        val service = AddDeclarationRecoveryService(store)
        val applied = service.recordApplied(service.prepare(request()).prepared()).recorded()
        val outcome = service.recover(applied.record.binding) { AddDeclarationRollbackResult.RolledBack }
        val required =
            RecoveryRequiredEvidence.Undurable(
                applied.record.binding,
                UndurableRecoveryRequirement.TERMINAL_PERSISTENCE_FAILED,
            )
        assertEquals(AddDeclarationRecoveryOutcome.RecoveryRequired(required), outcome)
        assertTrue(
            inner.current() !is MutationRecoveryRecord.AppliedWritesDurable,
            "A restored source left a journal that still replays the applied write",
        )
        val unresolved = assertInstanceOf(MutationRecoveryRecord.RollbackIntentDurable::class.java, inner.current())
        assertEquals(applied.record.digest, unresolved.applied.digest)
    }

    @Test
    fun `a rejected rollback reservation never touches the source`() {
        val inner = InMemoryMutationRecoveryEvidenceStore()
        val store =
            object : MutationRecoveryEvidenceStore by inner {
                override fun reserveRollback(record: MutationRecoveryRecord.RollbackIntentDurable) =
                    MutationRecoveryPersistResult.Rejected(MutationRecoveryEvidenceFailure.STORAGE_UNAVAILABLE)
            }
        val service = AddDeclarationRecoveryService(store)
        val applied = service.recordApplied(service.prepare(request()).prepared()).recorded()
        val outcome = service.recover(applied.record.binding) { error("Rollback requires a durable reservation") }
        val required =
            RecoveryRequiredEvidence.Undurable(
                applied.record.binding,
                UndurableRecoveryRequirement.ROLLBACK_INTENT_PERSISTENCE_FAILED,
            )
        assertEquals(AddDeclarationRecoveryOutcome.RecoveryRequired(required), outcome)
        assertEquals(applied.record.digest, inner.current().digest)
    }

    @Test
    fun `an unresolved reservation resumes and resolves to either terminal outcome`() {
        for (restored in listOf(true, false)) {
            val inner = InMemoryMutationRecoveryEvidenceStore()
            var lose = true
            val store =
                object : MutationRecoveryEvidenceStore by inner {
                    override fun <Record : MutationRecoveryRecord.Terminal> recordTerminal(
                        prior: MutationRecoveryRecord.RollbackIntentDurable,
                        record: Record,
                    ): MutationRecoveryPersistResult<Record> =
                        if (lose)
                            MutationRecoveryPersistResult.Rejected(MutationRecoveryEvidenceFailure.STORAGE_UNAVAILABLE)
                        else inner.recordTerminal(prior, record)
                }
            val service = AddDeclarationRecoveryService(store)
            val applied = service.recordApplied(service.prepare(request()).prepared()).recorded()
            val _ = service.recover(applied.record.binding) { AddDeclarationRollbackResult.RolledBack }
            val intent = assertInstanceOf(MutationRecoveryRecord.RollbackIntentDurable::class.java, inner.current())
            lose = false
            val outcome =
                service.recover(applied.record.binding) { resumed ->
                    assertEquals(intent.digest, resumed.digest)
                    if (restored) AddDeclarationRollbackResult.RolledBack
                    else AddDeclarationRollbackResult.Rejected(AddDeclarationRollbackFailure.CONTENT_DIVERGED)
                }
            if (restored) {
                assertInstanceOf(AddDeclarationRecoveryOutcome.RolledBack::class.java, outcome)
                assertInstanceOf(MutationRecoveryRecord.RolledBack::class.java, inner.current())
            } else {
                assertInstanceOf(AddDeclarationRecoveryOutcome.RecoveryRequired::class.java, outcome)
                assertInstanceOf(MutationRecoveryRecord.RecoveryRequired::class.java, inner.current())
            }
        }
    }
}
