package io.github.amichne.kast.change.apply

import io.github.amichne.kast.change.contract.AddDeclarationPlanId
import io.github.amichne.kast.change.contract.ChangePlan
import io.github.amichne.kast.change.recovery.AddDeclarationRecoveryOperationFailure
import io.github.amichne.kast.change.recovery.AddDeclarationRecoveryOutcome
import io.github.amichne.kast.change.recovery.AddDeclarationRecoveryPreparationFailure
import io.github.amichne.kast.change.recovery.AppliedAddDeclarationRecovery
import io.github.amichne.kast.change.recovery.RecoveryRequiredEvidence
import io.github.amichne.kast.evidence.contract.MutationPlanBinding
import io.github.amichne.kast.kernel.Refinement
import io.github.amichne.kast.symbol.contract.SymbolDiscoveryFileIdentity
import io.github.amichne.kast.workspace.contract.SemanticReadLease
import io.github.amichne.kast.workspace.contract.WorkspaceSourceContentHash

/** Finite service-level failures before a truthful terminal apply state exists. */
sealed interface AddDeclarationApplyFailure {
    data class Observation(val failure: SourceObservationFailure) : AddDeclarationApplyFailure

    data class Admission(val failure: MutationAdmissionFailure) : AddDeclarationApplyFailure

    data class RecoveryPreparation(val failure: AddDeclarationRecoveryPreparationFailure) : AddDeclarationApplyFailure

    data class RecoveryEvidence(val failure: AddDeclarationRecoveryOperationFailure) : AddDeclarationApplyFailure

    data class Write(val failure: SourceWriteFailure) : AddDeclarationApplyFailure
}

/** Closed KCS-017 apply states; only KCS-018 can refine [AppliedUnverified] further. */
sealed interface AddDeclarationApplyResult {
    data class Rejected(val failure: AddDeclarationApplyFailure) : AddDeclarationApplyResult

    data class RolledBack(
        val failure: SourceWriteFailure,
        val evidence: AddDeclarationRecoveryOutcome.RolledBack,
    ) : AddDeclarationApplyResult

    data class RecoveryRequired(
        val failure: SourceWriteFailure,
        val evidence: RecoveryRequiredEvidence,
    ) : AddDeclarationApplyResult
}

/** Exact physically applied source state that deliberately carries no semantic-success proof. */
class AppliedUnverified
private constructor(
    val planId: AddDeclarationPlanId,
    val source: SymbolDiscoveryFileIdentity.Workspace,
    val publication: MutationPlanPublication,
    val postimage: WorkspaceSourceContentHash,
    val recoveryBinding: MutationPlanBinding,
) : AddDeclarationApplyResult {
    val priorLease: SemanticReadLease
        get() = publication.applicationLease

    companion object {
        /**
         * Proof transition: `(MutationAuthority, AppliedSourceWrite, AppliedAddDeclarationRecovery) ->
         * AppliedUnverified`.
         *
         * Establishes exact singleton physical application durably chained to its preimage while preserving the prior
         * generation that must not be treated as verification. There is no expected failure because the service admits
         * only matching proofs. Raw content extraction is prohibited; KCS-018 may consume only the retained typed
         * identities and obligations.
         */
        internal fun issue(
            authority: MutationAuthority,
            write: AppliedSourceWrite,
            recovery: AppliedAddDeclarationRecovery,
        ): AppliedUnverified =
            AppliedUnverified(
                planId = authority.planId,
                source = authority.source,
                publication = authority.publication,
                postimage = write.content,
                recoveryBinding = recovery.record.binding,
            )

        fun restore(
            plan: ChangePlan,
            applicationLease: SemanticReadLease,
            applicationState: io.github.amichne.kast.workspace.contract.WorkspaceStateIdentity,
            postimage: WorkspaceSourceContentHash,
            recoveryBinding: MutationPlanBinding,
        ): Refinement<AppliedUnverified, AppliedUnverifiedRestorationFailure> {
            val source =
                plan.writes.entries.singleOrNull()?.source
                    ?: return Refinement.Rejected(AppliedUnverifiedRestorationFailure.WRITE_SET_NOT_SINGLETON)
            if (recoveryBinding.value != plan.planId.value) {
                return Refinement.Rejected(AppliedUnverifiedRestorationFailure.RECOVERY_BINDING_MISMATCH)
            }
            val publication =
                when (
                    val restored =
                        MutationPlanPublication.restore(
                            plan,
                            applicationLease,
                            applicationState,
                        )
                ) {
                    is Refinement.Refined -> restored.value
                    is Refinement.Rejected ->
                        return Refinement.Rejected(
                            when (restored.failure) {
                                MutationPlanPublicationRestorationFailure.WRITE_SET_NOT_SINGLETON ->
                                    AppliedUnverifiedRestorationFailure.WRITE_SET_NOT_SINGLETON
                                MutationPlanPublicationRestorationFailure.APPLICATION_ROOT_MISMATCH ->
                                    AppliedUnverifiedRestorationFailure.APPLICATION_ROOT_MISMATCH
                                MutationPlanPublicationRestorationFailure.APPLICATION_GENERATION_STALE ->
                                    AppliedUnverifiedRestorationFailure.APPLICATION_GENERATION_STALE
                                MutationPlanPublicationRestorationFailure.APPLICATION_STATE_MISMATCH ->
                                    AppliedUnverifiedRestorationFailure.APPLICATION_STATE_MISMATCH
                                MutationPlanPublicationRestorationFailure.APPLICATION_SUCCESSOR_UNSUPPORTED ->
                                    AppliedUnverifiedRestorationFailure.APPLICATION_SUCCESSOR_UNSUPPORTED
                            }
                        )
                }
            return Refinement.Refined(
                AppliedUnverified(
                    planId = plan.planId,
                    source = source,
                    publication = publication,
                    postimage = postimage,
                    recoveryBinding = recoveryBinding,
                )
            )
        }
    }
}

enum class AppliedUnverifiedRestorationFailure {
    WRITE_SET_NOT_SINGLETON,
    RECOVERY_BINDING_MISMATCH,
    APPLICATION_ROOT_MISMATCH,
    APPLICATION_GENERATION_STALE,
    APPLICATION_STATE_MISMATCH,
    APPLICATION_SUCCESSOR_UNSUPPORTED,
}

/** Internal physical-write boundary consumed by the verified public `change.apply` handler. */
fun interface AddDeclarationApplyOperations {
    /**
     * Proof transition: `AddDeclarationApplyRequest -> AddDeclarationApplyResult`.
     *
     * Returns [AppliedUnverified] only after exact admission, durable pre-write evidence, one authority-bound source
     * write, durable applied evidence, and exact physical observation. Expected failures are closed by
     * [AddDeclarationApplyResult]. Raw source and platform values remain inside the injected physical boundaries.
     */
    fun apply(request: AddDeclarationApplyRequest): AddDeclarationApplyResult
}
