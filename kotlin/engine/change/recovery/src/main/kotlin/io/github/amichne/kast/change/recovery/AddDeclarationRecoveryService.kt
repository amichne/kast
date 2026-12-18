package io.github.amichne.kast.change.recovery

import io.github.amichne.kast.evidence.contract.AppliedRecoveryWriteSet
import io.github.amichne.kast.evidence.contract.MutationPlanBinding
import io.github.amichne.kast.evidence.contract.MutationRecoveryEvidenceFailure
import io.github.amichne.kast.evidence.contract.MutationRecoveryEvidenceStore
import io.github.amichne.kast.evidence.contract.MutationRecoveryLoadResult
import io.github.amichne.kast.evidence.contract.MutationRecoveryPersistResult
import io.github.amichne.kast.evidence.contract.MutationRecoveryRecord
import io.github.amichne.kast.evidence.contract.PlannedRecoveryWrite
import io.github.amichne.kast.evidence.contract.RecoveryRequirement
import io.github.amichne.kast.evidence.contract.confirmedFor
import io.github.amichne.kast.kernel.Refinement

/** Host-neutral coordinator for durable AddDeclaration recovery evidence. */
class AddDeclarationRecoveryService(
    private val evidence: MutationRecoveryEvidenceStore,
    private val preWriteObservation: RecoveryPreWriteObservationPort = RecoveryPreWriteObservationPort.Unavailable,
) : RecoveryPreparationPort {
    /** Records an independently observed postimage after interruption, never a repeated source mutation. */
    fun recordObservedApplied(
        observation: ConfirmedRecoveryPostimage
    ): MutationRecoveryPersistResult<MutationRecoveryRecord.AppliedWritesDurable> {
        val prior = observation.record
        val writes =
            when (
                val admitted =
                    AppliedRecoveryWriteSet.admit(
                        prior.preparation.plannedWrites,
                        prior.preparation.plannedWrites.map(PlannedRecoveryWrite::source),
                    )
            ) {
                is Refinement.Refined -> admitted.value
                is Refinement.Rejected ->
                    return MutationRecoveryPersistResult.Rejected(MutationRecoveryEvidenceFailure.PRIOR_STATE_MISMATCH)
            }
        val applied =
            when (val transitioned = MutationRecoveryRecord.recordApplied(prior, writes)) {
                is Refinement.Refined -> transitioned.value
                is Refinement.Rejected ->
                    return MutationRecoveryPersistResult.Rejected(MutationRecoveryEvidenceFailure.PRIOR_STATE_MISMATCH)
            }
        return evidence.recordApplied(prior, applied).confirmedFor(applied)
    }

    override fun prepare(input: AddDeclarationRecoveryPreparation): PrepareAddDeclarationRecoveryResult =
        PreparedAddDeclarationRecovery.persist(input, evidence)

    fun recordApplied(prepared: PreparedAddDeclarationRecovery): RecordAppliedAddDeclarationResult =
        AppliedAddDeclarationRecovery.persist(prepared, evidence)

    /**
     * Proof transition: `(MutationPlanBinding, AddDeclarationRollbackPort) -> AddDeclarationRecoveryOutcome`.
     *
     * Resolves only to prior state, durably `RolledBack`, or explicitly `RecoveryRequired`. Evidence absence,
     * corruption, and unavailability never become mutation success. The rollback capability runs only under a durable
     * rollback reservation that this owner holds, so a lost terminal record leaves an unresolved reservation rather
     * than the applied claim, and a resumed reservation is claimed before the source is touched. Raw preimage
     * extraction is delegated only to the supplied rollback capability.
     */
    fun recover(
        binding: MutationPlanBinding,
        rollback: AddDeclarationRollbackPort,
    ): AddDeclarationRecoveryOutcome =
        when (val loaded = evidence.load(binding).forBinding(binding)) {
            is MutationRecoveryLoadResult.Absent ->
                AddDeclarationRecoveryOutcome.RecoveryRequired(
                    RecoveryRequiredEvidence.Undurable(
                        loaded.binding,
                        UndurableRecoveryRequirement.EVIDENCE_UNAVAILABLE,
                    )
                )
            is MutationRecoveryLoadResult.Rejected ->
                AddDeclarationRecoveryOutcome.RecoveryRequired(
                    RecoveryRequiredEvidence.Undurable(binding, loaded.failure.toRequirement())
                )
            is MutationRecoveryLoadResult.Found -> recoverFound(loaded.record, rollback)
        }

    private fun recoverFound(
        record: MutationRecoveryRecord,
        rollback: AddDeclarationRollbackPort,
    ): AddDeclarationRecoveryOutcome =
        when (record) {
            is MutationRecoveryRecord.PreWriteDurable ->
                when (val observed = preWriteObservation.observe(record)) {
                    is RecoveryPreWriteObservation.Confirmed ->
                        if (observed.preimage.record.digest == record.digest) {
                            AddDeclarationRecoveryOutcome.PriorState(
                                PriorStateEvidence.ObservedPreWrite(observed.preimage)
                            )
                        } else {
                            AddDeclarationRecoveryOutcome.RecoveryRequired(RecoveryRequiredEvidence.PreWrite(record))
                        }
                    is RecoveryPreWriteObservation.Rejected ->
                        AddDeclarationRecoveryOutcome.RecoveryRequired(RecoveryRequiredEvidence.PreWrite(record))
                }
            is MutationRecoveryRecord.AppliedWritesDurable -> reserveRollback(record, rollback)
            // An earlier owner stopped between reservation and terminal record; the source may be in either image.
            is MutationRecoveryRecord.RollbackIntentDurable -> resumeRollback(record, rollback)
            is MutationRecoveryRecord.RolledBack -> AddDeclarationRecoveryOutcome.RolledBack(record)
            is MutationRecoveryRecord.RecoveryRequired ->
                AddDeclarationRecoveryOutcome.RecoveryRequired(RecoveryRequiredEvidence.Durable(record))
        }

    private fun reserveRollback(
        applied: MutationRecoveryRecord.AppliedWritesDurable,
        rollback: AddDeclarationRollbackPort,
    ): AddDeclarationRecoveryOutcome {
        val intent = MutationRecoveryRecord.reserveRollback(applied)
        return when (val reserved = evidence.reserveRollback(intent).confirmedFor(intent)) {
            is MutationRecoveryPersistResult.Durable -> rollBack(reserved.record, rollback)
            is MutationRecoveryPersistResult.Rejected ->
                AddDeclarationRecoveryOutcome.RecoveryRequired(
                    RecoveryRequiredEvidence.Undurable(
                        applied.binding,
                        UndurableRecoveryRequirement.ROLLBACK_INTENT_PERSISTENCE_FAILED,
                    )
                )
        }
    }

    /** Only the holder of an unresolved reservation restores the source, so two owners never both act on it. */
    private fun resumeRollback(
        intent: MutationRecoveryRecord.RollbackIntentDurable,
        rollback: AddDeclarationRollbackPort,
    ): AddDeclarationRecoveryOutcome =
        when (val claimed = evidence.claimRollback(intent).confirmedFor(intent)) {
            is MutationRecoveryPersistResult.Durable -> rollBack(claimed.record, rollback)
            is MutationRecoveryPersistResult.Rejected ->
                AddDeclarationRecoveryOutcome.RecoveryRequired(
                    RecoveryRequiredEvidence.Undurable(intent.binding, claimed.failure.toClaimRequirement())
                )
        }

    private fun rollBack(
        intent: MutationRecoveryRecord.RollbackIntentDurable,
        rollback: AddDeclarationRollbackPort,
    ): AddDeclarationRecoveryOutcome =
        when (rollback.rollback(intent)) {
            AddDeclarationRollbackResult.RolledBack -> {
                val terminal = MutationRecoveryRecord.rolledBack(intent)
                when (val persisted = evidence.recordTerminal(intent, terminal).confirmedFor(terminal)) {
                    is MutationRecoveryPersistResult.Durable ->
                        AddDeclarationRecoveryOutcome.RolledBack(persisted.record)
                    is MutationRecoveryPersistResult.Rejected -> undurableTerminal(intent.binding)
                }
            }
            is AddDeclarationRollbackResult.Rejected -> {
                val terminal =
                    MutationRecoveryRecord.recoveryRequired(
                        intent,
                        RecoveryRequirement.ROLLBACK_REJECTED,
                    )
                when (val persisted = evidence.recordTerminal(intent, terminal).confirmedFor(terminal)) {
                    is MutationRecoveryPersistResult.Durable ->
                        AddDeclarationRecoveryOutcome.RecoveryRequired(
                            RecoveryRequiredEvidence.Durable(persisted.record)
                        )
                    is MutationRecoveryPersistResult.Rejected -> undurableTerminal(intent.binding)
                }
            }
        }

    private fun undurableTerminal(binding: MutationPlanBinding): AddDeclarationRecoveryOutcome.RecoveryRequired =
        AddDeclarationRecoveryOutcome.RecoveryRequired(
            RecoveryRequiredEvidence.Undurable(
                binding,
                UndurableRecoveryRequirement.TERMINAL_PERSISTENCE_FAILED,
            )
        )

    private fun MutationRecoveryEvidenceFailure.toRequirement(): UndurableRecoveryRequirement =
        when (this) {
            MutationRecoveryEvidenceFailure.CORRUPT_RECORD -> UndurableRecoveryRequirement.EVIDENCE_CORRUPT
            MutationRecoveryEvidenceFailure.RESERVATION_HELD -> UndurableRecoveryRequirement.ROLLBACK_RESERVATION_HELD
            MutationRecoveryEvidenceFailure.STORAGE_UNAVAILABLE,
            MutationRecoveryEvidenceFailure.PLAN_BINDING_COLLISION,
            MutationRecoveryEvidenceFailure.PRIOR_STATE_MISMATCH -> UndurableRecoveryRequirement.EVIDENCE_UNAVAILABLE
        }

    private fun MutationRecoveryEvidenceFailure.toClaimRequirement(): UndurableRecoveryRequirement =
        when (this) {
            MutationRecoveryEvidenceFailure.RESERVATION_HELD -> UndurableRecoveryRequirement.ROLLBACK_RESERVATION_HELD
            MutationRecoveryEvidenceFailure.CORRUPT_RECORD -> UndurableRecoveryRequirement.EVIDENCE_CORRUPT
            MutationRecoveryEvidenceFailure.STORAGE_UNAVAILABLE,
            MutationRecoveryEvidenceFailure.PLAN_BINDING_COLLISION,
            MutationRecoveryEvidenceFailure.PRIOR_STATE_MISMATCH -> UndurableRecoveryRequirement.ROLLBACK_CLAIM_FAILED
        }
}

/** Never observe or roll back a source selected by an unrelated record. */
private fun MutationRecoveryLoadResult.forBinding(expected: MutationPlanBinding): MutationRecoveryLoadResult {
    val actual =
        when (this) {
            is MutationRecoveryLoadResult.Absent -> binding
            is MutationRecoveryLoadResult.Found -> record.binding
            is MutationRecoveryLoadResult.Rejected -> return this
        }
    return if (actual == expected) this
    else MutationRecoveryLoadResult.Rejected(MutationRecoveryEvidenceFailure.CORRUPT_RECORD)
}
