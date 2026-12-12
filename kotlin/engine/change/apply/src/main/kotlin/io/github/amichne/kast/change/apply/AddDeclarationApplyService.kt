package io.github.amichne.kast.change.apply

import io.github.amichne.kast.change.recovery.AddDeclarationRecoveryOperationFailure
import io.github.amichne.kast.change.recovery.AddDeclarationRecoveryOutcome
import io.github.amichne.kast.change.recovery.AddDeclarationRecoveryService
import io.github.amichne.kast.change.recovery.AppliedAddDeclarationRecovery
import io.github.amichne.kast.change.recovery.PreparedAddDeclarationRecovery
import io.github.amichne.kast.change.recovery.RecordAppliedAddDeclarationResult
import io.github.amichne.kast.change.recovery.RecoveryRequiredEvidence
import io.github.amichne.kast.change.recovery.UndurableRecoveryRequirement
import io.github.amichne.kast.kernel.Refinement

/** Host-neutral KCS-017 mutation coordinator. */
class AddDeclarationApplyService(
    private val recovery: AddDeclarationRecoveryService,
    private val observer: AddDeclarationSourceObserver,
    private val writer: AddDeclarationSourceWriter,
    private val rollback: AddDeclarationSourceRollback,
    private val paths: MutationPathSyntax,
) : AddDeclarationApplyOperations {
    override fun apply(request: AddDeclarationApplyRequest): AddDeclarationApplyResult {
        val source =
            request.plan.writes.entries.singleOrNull()?.source
                ?: return AddDeclarationApplyResult.Rejected(
                    AddDeclarationApplyFailure.Admission(MutationAdmissionFailure.UNPLANNED_WRITE_SET)
                )
        val observed =
            when (val result = observer.observe(source)) {
                is SourceObservationResult.Observed -> result.source
                is SourceObservationResult.Rejected ->
                    return AddDeclarationApplyResult.Rejected(AddDeclarationApplyFailure.Observation(result.failure))
            }
        val prepared =
            when (
                val result =
                    PreparedMutation.prepare(
                        request = request,
                        observed = observed,
                        paths = paths,
                        recovery = recovery,
                    )
            ) {
                is Refinement.Refined -> result.value
                is Refinement.Rejected -> return AddDeclarationApplyResult.Rejected(result.failure)
            }
        val durability = RecoveryDurabilityBarrier(recovery, prepared.recovery)
        return resolveWrite(prepared, durability, writer.write(prepared.authority, durability))
    }

    private fun resolveWrite(
        prepared: PreparedMutation,
        durability: RecoveryDurabilityBarrier,
        result: SourceWriteResult,
    ): AddDeclarationApplyResult {
        val authority = prepared.authority
        return when (result) {
            is SourceWriteResult.Applied ->
                when (val state = durability.current()) {
                    is ApplyDurabilityState.Durable ->
                        when (val confirmed = prepared.confirm(result.write, state.recovery)) {
                            is Refinement.Refined -> confirmed.value
                            is Refinement.Rejected -> recoverAfterFault(authority, confirmed.failure)
                        }
                    ApplyDurabilityState.Awaiting,
                    is ApplyDurabilityState.Rejected -> undurable(authority, SourceWriteFailure.DURABILITY_REJECTED)
                }
            is SourceWriteResult.RejectedBeforeMutation ->
                resolveRejected(authority, durability.current(), result.failure)
            is SourceWriteResult.RejectedAfterRollback ->
                resolveRejected(authority, durability.current(), result.failure)
            is SourceWriteResult.RecoveryRequired ->
                when (durability.current()) {
                    is ApplyDurabilityState.Durable -> recoverAfterFault(authority, result.failure)
                    ApplyDurabilityState.Awaiting,
                    is ApplyDurabilityState.Rejected -> undurable(authority, result.failure)
                }
        }
    }

    private fun resolveRejected(
        authority: MutationAuthority,
        state: ApplyDurabilityState,
        failure: SourceWriteFailure,
    ): AddDeclarationApplyResult =
        when (state) {
            ApplyDurabilityState.Awaiting,
            is ApplyDurabilityState.Rejected ->
                AddDeclarationApplyResult.Rejected(AddDeclarationApplyFailure.Write(failure))
            is ApplyDurabilityState.Durable -> recoverAfterFault(authority, failure)
        }

    private fun recoverAfterFault(
        authority: MutationAuthority,
        failure: SourceWriteFailure,
    ): AddDeclarationApplyResult =
        when (
            val outcome =
                recovery.recover(authority.binding) { record ->
                    rollback.rollback(authority, record)
                }
        ) {
            is AddDeclarationRecoveryOutcome.RolledBack -> AddDeclarationApplyResult.RolledBack(failure, outcome)
            is AddDeclarationRecoveryOutcome.RecoveryRequired ->
                AddDeclarationApplyResult.RecoveryRequired(failure, outcome.evidence)
            is AddDeclarationRecoveryOutcome.PriorState -> undurable(authority, failure)
        }

    private fun undurable(
        authority: MutationAuthority,
        failure: SourceWriteFailure,
    ): AddDeclarationApplyResult.RecoveryRequired =
        AddDeclarationApplyResult.RecoveryRequired(
            failure,
            RecoveryRequiredEvidence.Undurable(
                authority.binding,
                UndurableRecoveryRequirement.EVIDENCE_UNAVAILABLE,
            ),
        )
}

private sealed interface ApplyDurabilityState {
    data object Awaiting : ApplyDurabilityState

    data class Durable(val recovery: AppliedAddDeclarationRecovery) : ApplyDurabilityState

    data class Rejected(val failure: AddDeclarationRecoveryOperationFailure) : ApplyDurabilityState
}

private class RecoveryDurabilityBarrier(
    private val recovery: AddDeclarationRecoveryService,
    private val prepared: PreparedAddDeclarationRecovery,
) : MutationDurabilityBarrier {
    private var state: ApplyDurabilityState = ApplyDurabilityState.Awaiting

    @Synchronized
    override fun recordApplied(): MutationDurabilityResult =
        when (state) {
            ApplyDurabilityState.Awaiting ->
                when (val result = recovery.recordApplied(prepared)) {
                    is RecordAppliedAddDeclarationResult.Recorded -> {
                        state = ApplyDurabilityState.Durable(result.recovery)
                        MutationDurabilityResult.Durable
                    }
                    is RecordAppliedAddDeclarationResult.Rejected -> {
                        state = ApplyDurabilityState.Rejected(result.failure)
                        MutationDurabilityResult.Rejected(MutationDurabilityFailure.RECOVERY_EVIDENCE_REJECTED)
                    }
                }
            is ApplyDurabilityState.Durable,
            is ApplyDurabilityState.Rejected ->
                MutationDurabilityResult.Rejected(MutationDurabilityFailure.ALREADY_DECIDED)
        }

    @Synchronized fun current(): ApplyDurabilityState = state
}
