package io.github.amichne.kast.change.apply

import io.github.amichne.kast.change.contract.ChangePlanIdentity
import io.github.amichne.kast.change.contract.LiveChangeApplicationClaim
import io.github.amichne.kast.change.contract.LiveChangeBasisComparison
import io.github.amichne.kast.change.contract.LiveChangePlan
import io.github.amichne.kast.change.contract.SourceTextMutation
import io.github.amichne.kast.change.recovery.AddDeclarationRecoveryPreparation
import io.github.amichne.kast.change.recovery.PrepareAddDeclarationRecoveryResult
import io.github.amichne.kast.change.recovery.PreparedAddDeclarationRecovery
import io.github.amichne.kast.change.recovery.RecoveryPreparationPort
import io.github.amichne.kast.kernel.Refinement
import io.github.amichne.kast.workspace.contract.LiveSemanticReadAuthority
import io.github.amichne.kast.workspace.contract.WorkspaceSearchScopeModel
import io.github.amichne.kast.workspace.contract.WorkspaceSourceContentHash

enum class LiveMutationAdmissionFailure {
    BASIS_MOVED,
    SOURCE_MISMATCH,
    READ_ONLY,
    POSTIMAGE_INVALID,
    RECOVERY_INVALID,
    RECOVERY_UNAVAILABLE,
    ATTEMPT_UNAVAILABLE,
}

sealed interface LiveMutationPreparation {
    data class Ready(val authority: LiveMutationAuthority) : LiveMutationPreparation

    data object AlreadyAttempted : LiveMutationPreparation

    data object AttemptInterrupted : LiveMutationPreparation

    data object Withheld : LiveMutationPreparation

    data class Rejected(val failure: LiveMutationAdmissionFailure) : LiveMutationPreparation
}

data class LiveMutationCandidate(
    val plan: LiveChangePlan,
    val current: LiveSemanticReadAuthority,
    val model: WorkspaceSearchScopeModel,
    val observed: ObservedMutationSource,
)

/** A fresh admitted candidate plus permanent attempt claim, and durable preimage. */
class LiveMutationAuthority
private constructor(
    val plan: LiveChangePlan,
    val recovery: PreparedAddDeclarationRecovery,
    private val preimage: ObservedMutationSource,
    private val postimage: DerivedMutationPostimage,
) {
    val expectedPostimage: WorkspaceSourceContentHash
        get() = postimage.content

    val source
        get() = plan.target.file

    fun preimageTextAtIntellijBoundary(): String = preimage.text

    fun postimageTextAtIntellijBoundary(): String = postimage.text

    fun mutationsAtIntellijBoundary(): List<SourceTextMutation> = postimage.mutations

    companion object {
        fun prepare(
            candidate: LiveMutationCandidate,
            attempts: LiveMutationAttemptStore,
            recovery: RecoveryPreparationPort,
        ): LiveMutationPreparation {
            val admitted =
                when (val result = admitCandidate(candidate)) {
                    is Refinement.Refined -> result.value
                    is Refinement.Rejected -> return rejected(result.failure)
                }
            val (identity, preparation, postimage) = admitted
            val plan = candidate.plan
            val observed = candidate.observed
            // Only check liveness inside the owner monitor. Storage and source work may block.
            if (candidate.current.withCurrentOwner { Unit } is Refinement.Rejected)
                return rejected(LiveMutationAdmissionFailure.BASIS_MOVED)
            when (val attempt = attempts.claimApplication(identity)) {
                is LiveChangeApplicationClaim.Claimed -> {
                    // The attempt may already be permanent. Never retry or advance a different plan.
                    if (attempt.identity != identity) return LiveMutationPreparation.AttemptInterrupted
                }
                LiveChangeApplicationClaim.AlreadyAttempted -> return LiveMutationPreparation.AlreadyAttempted
                LiveChangeApplicationClaim.Missing,
                is LiveChangeApplicationClaim.Rejected ->
                    return rejected(LiveMutationAdmissionFailure.ATTEMPT_UNAVAILABLE)
            }
            if (candidate.current.withCurrentOwner { Unit } is Refinement.Rejected)
                return attempts.withhold(WithheldMutation.afterClaim(identity, preparation.binding))
            val prepared =
                when (val result = recovery.prepare(preparation)) {
                    is PrepareAddDeclarationRecoveryResult.Prepared -> result.recovery
                    is PrepareAddDeclarationRecoveryResult.Rejected -> return LiveMutationPreparation.AttemptInterrupted
                }
            if (prepared.input !== preparation) return LiveMutationPreparation.AttemptInterrupted
            if (candidate.current.withCurrentOwner { Unit } is Refinement.Rejected)
                return attempts.withhold(WithheldMutation.afterPreparation(identity, prepared.record))
            return LiveMutationPreparation.Ready(
                LiveMutationAuthority(
                    plan = plan,
                    recovery = prepared,
                    preimage = observed,
                    postimage = postimage,
                )
            )
        }

        private data class AdmittedCandidate(
            val identity: ChangePlanIdentity,
            val preparation: AddDeclarationRecoveryPreparation,
            val postimage: DerivedMutationPostimage,
        )

        private fun admitCandidate(
            candidate: LiveMutationCandidate
        ): Refinement<AdmittedCandidate, LiveMutationAdmissionFailure> {
            val plan = candidate.plan
            val current = candidate.current
            val model = candidate.model
            val observed = candidate.observed
            if (plan.basis.observation.compare(current.reference, model) != LiveChangeBasisComparison.UNCHANGED) {
                return Refinement.Rejected(LiveMutationAdmissionFailure.BASIS_MOVED)
            }
            if (observed.source != plan.target.file || observed.content != plan.content) {
                return Refinement.Rejected(LiveMutationAdmissionFailure.SOURCE_MISMATCH)
            }
            if (observed.access != SourceWriteAccess.Writable)
                return Refinement.Rejected(LiveMutationAdmissionFailure.READ_ONLY)
            val write =
                plan.writes.entries.singleOrNull()
                    ?: return Refinement.Rejected(LiveMutationAdmissionFailure.SOURCE_MISMATCH)
            val postimage =
                when (val derived = DerivedMutationPostimage.derive(observed, write.mutations)) {
                    is Refinement.Refined -> derived.value
                    is Refinement.Rejected -> return Refinement.Rejected(LiveMutationAdmissionFailure.POSTIMAGE_INVALID)
                }
            val preparation =
                when (val admitted = AddDeclarationRecoveryPreparation.fromPlan(plan, observed.recoveryPreimage)) {
                    is Refinement.Refined -> admitted.value
                    is Refinement.Rejected -> return Refinement.Rejected(LiveMutationAdmissionFailure.RECOVERY_INVALID)
                }
            val identity = checkNotNull(ChangePlanIdentity.parse("plan:${plan.planId.value}"))
            return Refinement.Refined(AdmittedCandidate(identity, preparation, postimage))
        }

        private fun rejected(failure: LiveMutationAdmissionFailure) = LiveMutationPreparation.Rejected(failure)
    }
}

/** Exact singleton postimage observed after durability and save, retaining its admitted application. */
class LiveAppliedSourceWrite
private constructor(val authority: LiveMutationAuthority, val content: WorkspaceSourceContentHash) {
    companion object {
        fun observe(
            authority: LiveMutationAuthority,
            bytes: ByteArray,
            paths: Set<String>,
        ): Refinement<LiveAppliedSourceWrite, AppliedSourceWriteFailure> {
            if (paths != setOf(authority.source.path.value))
                return Refinement.Rejected(AppliedSourceWriteFailure.CHANGED_WRITE_SET_MISMATCH)
            val observed =
                when (
                    val captured = ObservedMutationSource.capture(authority.source, bytes, SourceWriteAccess.Writable)
                ) {
                    is Refinement.Refined -> captured.value
                    is Refinement.Rejected -> return Refinement.Rejected(AppliedSourceWriteFailure.INVALID_CONTENT)
                }
            if (
                observed.content != authority.expectedPostimage ||
                    observed.text != authority.postimageTextAtIntellijBoundary()
            ) {
                return Refinement.Rejected(AppliedSourceWriteFailure.POSTIMAGE_MISMATCH)
            }
            return Refinement.Refined(LiveAppliedSourceWrite(authority, observed.content))
        }
    }
}

sealed interface LiveSourceWriteResult {
    data class Applied(val write: LiveAppliedSourceWrite) : LiveSourceWriteResult

    data class RejectedBeforeMutation(val failure: SourceWriteFailure) : LiveSourceWriteResult

    data class RejectedAfterRollback(val failure: SourceWriteFailure) : LiveSourceWriteResult

    data class RecoveryRequired(val failure: SourceWriteFailure) : LiveSourceWriteResult
}
