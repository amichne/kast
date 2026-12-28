package io.github.amichne.kast.runtime.hosted

import io.github.amichne.kast.change.contract.ChangePlanIdentity
import io.github.amichne.kast.change.contract.LiveChangeApplicationHistory
import io.github.amichne.kast.change.contract.LiveChangePlan
import io.github.amichne.kast.change.protocol.liveChangeEvidence
import io.github.amichne.kast.change.protocol.protocolPreview
import io.github.amichne.kast.change.verify.BindingComparisonScope
import io.github.amichne.kast.change.verify.HistoricalBindingComparison
import io.github.amichne.kast.change.verify.HistoricalLiveAddDeclarationReceipt
import io.github.amichne.kast.change.verify.HistoricalLiveReplaceBodyReceipt
import io.github.amichne.kast.change.verify.LiveChangeReplay
import io.github.amichne.kast.change.verify.LiveReceiptEncoding
import io.github.amichne.kast.change.verify.ReceiptCodec
import io.github.amichne.kast.change.verify.replay
import io.github.amichne.kast.evidence.contract.UnfinishedEdits
import io.github.amichne.kast.kernel.OperationOutcome
import io.github.amichne.kast.kernel.Refinement
import io.github.amichne.kast.protocol.contract.CanonicalOperation
import io.github.amichne.kast.protocol.contract.ChangeApplyRecoveryReason
import io.github.amichne.kast.protocol.contract.ChangeApplyRejection
import io.github.amichne.kast.protocol.contract.ChangeApplyResult
import io.github.amichne.kast.protocol.contract.ChangeBindingComparison
import io.github.amichne.kast.protocol.contract.ChangeBindingScope

internal sealed interface HostedApplicationHistory {
    data object Unattempted : HostedApplicationHistory

    data class Terminal(val outcome: HostedApplyOutcome) : HostedApplicationHistory
}

internal fun observeHostedApplication(
    resources: HostedChangeResources,
    plan: LiveChangePlan,
): HostedApplicationHistory {
    val identity = checkNotNull(ChangePlanIdentity.parse("plan:${plan.planId.value}"))
    val replay = resources.receipts.loadReceipt(identity).replay(plan, resources.journal::load)
    return observeHostedApplication(plan, replay) {
        resources.attempts.applicationHistory(identity)
    }
}

/** Only the exact journaled write can replay success. Any uncertain history blocks a repeated write. */
@OptIn(ReceiptCodec::class)
internal fun observeHostedApplication(
    plan: LiveChangePlan,
    match: LiveChangeReplay,
    history: () -> LiveChangeApplicationHistory,
): HostedApplicationHistory =
    when (match) {
        is LiveChangeReplay.Applied ->
            HostedApplicationHistory.Terminal(
                OperationOutcome.Complete(
                    liveChangeEvidence(
                        CanonicalOperation.CHANGE_APPLY,
                        match.receipt.after.reference,
                        when (val stored = match.receipt) {
                            is HistoricalLiveAddDeclarationReceipt ->
                                ChangeApplyResult.Verified(
                                    hostedProtocolText(LiveReceiptEncoding.identity(stored)),
                                    stored.plan.protocolPreview(),
                                    stored.bindings.protocolBindings(),
                                )
                            is HistoricalLiveReplaceBodyReceipt ->
                                ChangeApplyResult.VerifiedBody(
                                    hostedProtocolText(LiveReceiptEncoding.identity(stored)),
                                    hostedProtocolText(LiveReceiptEncoding.reference(stored)),
                                    stored.plan.protocolPreview(),
                                )
                        },
                    )
                )
            )
        LiveChangeReplay.RolledBack ->
            HostedApplicationHistory.Terminal(OperationOutcome.Rejected(ChangeApplyRejection.ROLLED_BACK))
        LiveChangeReplay.Unconfirmed -> interruptedApplication(plan)
        LiveChangeReplay.Missing ->
            when (history()) {
                LiveChangeApplicationHistory.NeverAttempted -> HostedApplicationHistory.Unattempted
                LiveChangeApplicationHistory.Withheld ->
                    HostedApplicationHistory.Terminal(
                        OperationOutcome.Rejected(ChangeApplyRejection.WRITE_SCOPE_REJECTED)
                    )
                LiveChangeApplicationHistory.Attempted,
                is LiveChangeApplicationHistory.Rejected -> interruptedApplication(plan)
                LiveChangeApplicationHistory.Missing ->
                    HostedApplicationHistory.Terminal(OperationOutcome.Rejected(ChangeApplyRejection.PLAN_NOT_FOUND))
            }
    }

/** The plan of the new edit has no attempt, so each listed edit is an earlier one. Its content must be safe first. */
internal fun UnfinishedEdits.admitNewEdit(): Refinement<Unit, ChangeApplyRejection> =
    when (this) {
        is UnfinishedEdits.Listed ->
            if (edits.isEmpty()) Refinement.Refined(Unit)
            else Refinement.Rejected(ChangeApplyRejection.EARLIER_EDIT_UNFINISHED)
        is UnfinishedEdits.Rejected -> Refinement.Rejected(ChangeApplyRejection.WRITE_SCOPE_REJECTED)
    }

/** A replayed receipt states the comparison that it stored, and never one that a later Host would make. */
internal fun HistoricalBindingComparison.protocolBindings(): ChangeBindingComparison =
    when (this) {
        HistoricalBindingComparison.NotRecorded -> ChangeBindingComparison.NotRecorded
        is HistoricalBindingComparison.Compared ->
            ChangeBindingComparison.Compared(
                when (scope) {
                    BindingComparisonScope.WORKSPACE_SOURCES -> ChangeBindingScope.WORKSPACE_SOURCES
                }
            )
    }

private fun interruptedApplication(plan: LiveChangePlan) =
    HostedApplicationHistory.Terminal(recoveryRequired(plan, ChangeApplyRecoveryReason.ATTEMPT_INTERRUPTED))

/** Admission can race a durable attempt; preserve newly recorded effects before projecting failure. */
internal fun rejectionAfterHistory(
    resources: HostedChangeResources,
    plan: LiveChangePlan,
    failure: ChangeApplyRejection,
): HostedApplyOutcome =
    when (val history = observeHostedApplication(resources, plan)) {
        HostedApplicationHistory.Unattempted -> OperationOutcome.Rejected(failure)
        is HostedApplicationHistory.Terminal -> history.outcome
    }
