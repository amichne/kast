package io.github.amichne.kast.evidence.contract

import io.github.amichne.kast.kernel.Refinement

enum class MutationRecoveryStage {
    PRE_WRITE_DURABLE,
    APPLIED_WRITES_DURABLE,
    ROLLBACK_INTENT_DURABLE,
    ROLLED_BACK,
    RECOVERY_REQUIRED,
}

@JvmInline value class MutationRecoveryStateVersion internal constructor(val value: Int)

@JvmInline value class MutationRecoveryRecordDigest internal constructor(val value: String)

enum class RecoveryRequirement {
    ROLLBACK_REJECTED
}

enum class MutationRecoveryRecordFailure {
    APPLIED_WRITE_SET_MISMATCH
}

/** Closed durable recovery states bound transitively to exact plan and pre-write evidence. */
sealed interface MutationRecoveryRecord {
    val preparation: MutationRecoveryPreparation
    val stage: MutationRecoveryStage
    val version: MutationRecoveryStateVersion
    val digest: MutationRecoveryRecordDigest

    val binding: MutationPlanBinding
        get() = preparation.binding

    class PreWriteDurable
    internal constructor(
        override val preparation: MutationRecoveryPreparation,
        override val digest: MutationRecoveryRecordDigest,
    ) : MutationRecoveryRecord {
        override val stage: MutationRecoveryStage = MutationRecoveryStage.PRE_WRITE_DURABLE
        override val version: MutationRecoveryStateVersion = MutationRecoveryStateVersion(0)
    }

    class AppliedWritesDurable
    internal constructor(
        val priorDigest: MutationRecoveryRecordDigest,
        override val preparation: MutationRecoveryPreparation,
        val appliedWrites: AppliedRecoveryWriteSet,
        override val digest: MutationRecoveryRecordDigest,
    ) : MutationRecoveryRecord {
        override val stage: MutationRecoveryStage = MutationRecoveryStage.APPLIED_WRITES_DURABLE
        override val version: MutationRecoveryStateVersion = MutationRecoveryStateVersion(1)
    }

    /**
     * A durable reservation of the version-two transition for one exact applied set, recorded before any source is
     * restored. It never claims the applied write and never claims a rollback.
     */
    class RollbackIntentDurable
    internal constructor(
        val applied: AppliedWritesDurable,
        override val digest: MutationRecoveryRecordDigest,
    ) : MutationRecoveryRecord {
        override val preparation: MutationRecoveryPreparation
            get() = applied.preparation

        override val stage: MutationRecoveryStage = MutationRecoveryStage.ROLLBACK_INTENT_DURABLE
        override val version: MutationRecoveryStateVersion = MutationRecoveryStateVersion(2)
    }

    sealed interface Terminal : MutationRecoveryRecord {
        val priorDigest: MutationRecoveryRecordDigest
        val appliedWrites: AppliedRecoveryWriteSet
    }

    class RolledBack
    internal constructor(
        override val priorDigest: MutationRecoveryRecordDigest,
        override val preparation: MutationRecoveryPreparation,
        override val appliedWrites: AppliedRecoveryWriteSet,
        override val digest: MutationRecoveryRecordDigest,
    ) : Terminal {
        override val stage: MutationRecoveryStage = MutationRecoveryStage.ROLLED_BACK
        override val version: MutationRecoveryStateVersion = MutationRecoveryStateVersion(2)
    }

    class RecoveryRequired
    internal constructor(
        override val priorDigest: MutationRecoveryRecordDigest,
        override val preparation: MutationRecoveryPreparation,
        override val appliedWrites: AppliedRecoveryWriteSet,
        val requirement: RecoveryRequirement,
        override val digest: MutationRecoveryRecordDigest,
    ) : Terminal {
        override val stage: MutationRecoveryStage = MutationRecoveryStage.RECOVERY_REQUIRED
        override val version: MutationRecoveryStateVersion = MutationRecoveryStateVersion(2)
    }

    companion object {
        /**
         * Proof transition: `MutationRecoveryPreparation -> PreWriteDurable`.
         *
         * Establishes version-zero state whose digest binds the exact plan and every byte-exact preimage. There is no
         * expected failure because the input is already admitted. Raw state extraction is permitted only at the SQLite
         * boundary.
         */
        fun prepare(preparation: MutationRecoveryPreparation): PreWriteDurable =
            PreWriteDurable(
                preparation,
                digest(preparation, MutationRecoveryStage.PRE_WRITE_DURABLE, emptyList()),
            )

        /**
         * Proof transition: `(PreWriteDurable, AppliedRecoveryWriteSet) -> Refinement< AppliedWritesDurable,
         * MutationRecoveryRecordFailure>`.
         *
         * Establishes a version-one applied set chained to exact durable pre-write evidence.
         * [MutationRecoveryRecordFailure] is the closed expected failure. Raw state extraction is permitted only at the
         * SQLite boundary.
         */
        fun recordApplied(
            prior: PreWriteDurable,
            appliedWrites: AppliedRecoveryWriteSet,
        ): Refinement<AppliedWritesDurable, MutationRecoveryRecordFailure> {
            if (
                appliedWrites.sources.any { source ->
                    prior.preparation.plannedWrites.none { write -> write.source == source }
                }
            ) {
                return Refinement.Rejected(MutationRecoveryRecordFailure.APPLIED_WRITE_SET_MISMATCH)
            }
            return Refinement.Refined(
                AppliedWritesDurable(
                    prior.digest,
                    prior.preparation,
                    appliedWrites,
                    digest(
                        prior.preparation,
                        MutationRecoveryStage.APPLIED_WRITES_DURABLE,
                        appliedWrites.sources,
                        prior.digest,
                    ),
                )
            )
        }

        /**
         * Proof transition: `AppliedWritesDurable -> RollbackIntentDurable`.
         *
         * Establishes the rollback reservation bound to the exact applied digest. A source may be restored only after
         * this record is durable. There is no expected failure. Raw state extraction is permitted only at the SQLite
         * boundary.
         */
        fun reserveRollback(prior: AppliedWritesDurable): RollbackIntentDurable =
            RollbackIntentDurable(
                prior,
                digest(
                    prior.preparation,
                    MutationRecoveryStage.ROLLBACK_INTENT_DURABLE,
                    prior.appliedWrites.sources,
                    prior.digest,
                ),
            )

        /**
         * Proof transition: `RollbackIntentDurable -> RolledBack`.
         *
         * Resolves the reservation into a terminal version-two rollback record chained to the exact applied set. There
         * is no expected failure because physical rollback success is already carried by the caller. Raw state
         * extraction is permitted only at the SQLite boundary.
         */
        fun rolledBack(intent: RollbackIntentDurable): RolledBack {
            val prior = intent.applied
            return RolledBack(
                prior.digest,
                prior.preparation,
                prior.appliedWrites,
                digest(
                    prior.preparation,
                    MutationRecoveryStage.ROLLED_BACK,
                    prior.appliedWrites.sources,
                    prior.digest,
                ),
            )
        }

        /**
         * Proof transition: `(RollbackIntentDurable, RecoveryRequirement) -> RecoveryRequired`.
         *
         * Resolves the reservation into a terminal version-two unresolved recovery record chained to the exact applied
         * set and finite reason. There is no expected failure. Raw state extraction is permitted only at the SQLite
         * boundary.
         */
        fun recoveryRequired(
            intent: RollbackIntentDurable,
            requirement: RecoveryRequirement,
        ): RecoveryRequired {
            val prior = intent.applied
            return RecoveryRequired(
                prior.digest,
                prior.preparation,
                prior.appliedWrites,
                requirement,
                digest(
                    prior.preparation,
                    MutationRecoveryStage.RECOVERY_REQUIRED,
                    prior.appliedWrites.sources,
                    prior.digest,
                    RecoveryDigestRequirement.Present(requirement),
                ),
            )
        }

        private fun digest(
            preparation: MutationRecoveryPreparation,
            stage: MutationRecoveryStage,
            applied: List<RecoverySourcePath>,
            prior: MutationRecoveryRecordDigest = MutationRecoveryRecordDigest("0".repeat(64)),
            requirement: RecoveryDigestRequirement = RecoveryDigestRequirement.Absent,
        ): MutationRecoveryRecordDigest {
            val canonical = buildString {
                appendRecoveryField(preparation.binding.value)
                preparation.plannedWrites.forEach { write ->
                    appendRecoveryField(write.source.value)
                    appendRecoveryField(write.preimage.digest.value)
                    appendRecoveryField(write.preimage.encodedContent.value)
                }
                appendRecoveryField(stage.name)
                appendRecoveryField(prior.value)
                applied.forEach { source -> appendRecoveryField(source.value) }
                appendRecoveryField(
                    when (requirement) {
                        RecoveryDigestRequirement.Absent -> ""
                        is RecoveryDigestRequirement.Present -> requirement.value.name
                    }
                )
            }
            return MutationRecoveryRecordDigest(sha256(canonical.toByteArray()))
        }
    }
}

private sealed interface RecoveryDigestRequirement {
    data object Absent : RecoveryDigestRequirement

    data class Present(val value: RecoveryRequirement) : RecoveryDigestRequirement
}
