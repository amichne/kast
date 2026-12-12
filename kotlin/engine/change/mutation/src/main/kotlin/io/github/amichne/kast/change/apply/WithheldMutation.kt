package io.github.amichne.kast.change.apply

import io.github.amichne.kast.change.contract.ChangePlanIdentity
import io.github.amichne.kast.change.contract.LiveChangeApplicationStore
import io.github.amichne.kast.change.contract.LiveChangePlanStoreFailure
import io.github.amichne.kast.evidence.contract.MutationPlanBinding
import io.github.amichne.kast.evidence.contract.MutationRecoveryLoadResult
import io.github.amichne.kast.evidence.contract.MutationRecoveryRecord
import io.github.amichne.kast.evidence.contract.MutationRecoveryRecordDigest
import io.github.amichne.kast.kernel.Refinement

/** The claim is permanent even if its read owner moves before granting write authority. */
interface LiveMutationAttemptStore : LiveChangeApplicationStore {
    fun recordWithheld(proof: WithheldMutation): Refinement<WithheldMutation, LiveChangePlanStoreFailure>
}

/** Only admission can attest that it stopped before issuing authority for this exact attempt. */
class WithheldMutation
private constructor(
    val identity: ChangePlanIdentity,
    val binding: MutationPlanBinding,
    private val checkpoint: Checkpoint,
) {
    private sealed interface Checkpoint {
        data object Claimed : Checkpoint

        data class Prepared(val digest: MutationRecoveryRecordDigest) : Checkpoint
    }

    fun matches(journal: MutationRecoveryLoadResult): Boolean =
        when (journal) {
            is MutationRecoveryLoadResult.Absent -> binding == journal.binding && checkpoint == Checkpoint.Claimed
            is MutationRecoveryLoadResult.Found ->
                journal.record is MutationRecoveryRecord.PreWriteDurable &&
                    binding == journal.record.binding &&
                    checkpoint == Checkpoint.Prepared(journal.record.digest)
            is MutationRecoveryLoadResult.Rejected -> false
        }

    internal companion object {
        @JvmSynthetic
        internal fun afterClaim(identity: ChangePlanIdentity, binding: MutationPlanBinding): WithheldMutation =
            WithheldMutation(identity, binding, Checkpoint.Claimed)

        @JvmSynthetic
        internal fun afterPreparation(
            identity: ChangePlanIdentity,
            record: MutationRecoveryRecord.PreWriteDurable,
        ): WithheldMutation = WithheldMutation(identity, record.binding, Checkpoint.Prepared(record.digest))
    }
}

internal fun LiveMutationAttemptStore.withhold(proof: WithheldMutation): LiveMutationPreparation =
    when (val result = recordWithheld(proof)) {
        is Refinement.Refined ->
            if (result.value === proof) LiveMutationPreparation.Withheld else LiveMutationPreparation.AttemptInterrupted
        is Refinement.Rejected -> LiveMutationPreparation.AttemptInterrupted
    }
