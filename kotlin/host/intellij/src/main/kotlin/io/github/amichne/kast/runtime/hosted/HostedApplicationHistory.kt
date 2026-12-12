package io.github.amichne.kast.runtime.hosted

import io.github.amichne.kast.change.verify.forPlan
import io.github.amichne.kast.change.contract.ChangePlanIdentity
import io.github.amichne.kast.change.contract.LiveChangeApplicationHistory
import io.github.amichne.kast.change.contract.LiveChangePlan
import io.github.amichne.kast.change.protocol.liveChangeEvidence
import io.github.amichne.kast.change.protocol.protocolPreview
import io.github.amichne.kast.change.verify.HistoricalLiveAddDeclarationReceipt
import io.github.amichne.kast.change.verify.HistoricalLiveReplaceBodyReceipt
import io.github.amichne.kast.change.verify.LiveChangeReceiptLookup
import io.github.amichne.kast.change.verify.LiveReceiptEncoding
import io.github.amichne.kast.change.verify.ReceiptCodec
import io.github.amichne.kast.kernel.OperationOutcome
import io.github.amichne.kast.protocol.contract.CanonicalOperation
import io.github.amichne.kast.protocol.contract.ChangeApplyRecoveryReason
import io.github.amichne.kast.protocol.contract.ChangeApplyRejection
import io.github.amichne.kast.protocol.contract.ChangeApplyResult

internal sealed interface HostedApplicationHistory {
    data object Unattempted : HostedApplicationHistory

    data class Terminal(val outcome: HostedApplyOutcome) : HostedApplicationHistory
}

internal fun observeHostedApplication(
    resources: HostedChangeResources,
    plan: LiveChangePlan,
): HostedApplicationHistory {
    val identity = checkNotNull(ChangePlanIdentity.parse("plan:${plan.planId.value}"))
    return observeHostedApplication(plan, resources.receipts.loadReceipt(identity)) {
        resources.attempts.applicationHistory(identity)
    }
}

/** Receipt wins over attempt state; unreadable history never authorizes another write. */
@OptIn(ReceiptCodec::class)
internal fun observeHostedApplication(
    plan: LiveChangePlan,
    receipt: LiveChangeReceiptLookup,
    history: () -> LiveChangeApplicationHistory,
): HostedApplicationHistory =
    when (val match = receipt.forPlan(plan)) {
        is LiveChangeReceiptLookup.Found ->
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
        is LiveChangeReceiptLookup.Rejected -> interruptedApplication(plan)
        LiveChangeReceiptLookup.Missing ->
            when (history()) {
                LiveChangeApplicationHistory.NeverAttempted -> HostedApplicationHistory.Unattempted
                LiveChangeApplicationHistory.Attempted,
                is LiveChangeApplicationHistory.Rejected -> interruptedApplication(plan)
                LiveChangeApplicationHistory.Missing ->
                    HostedApplicationHistory.Terminal(OperationOutcome.Rejected(ChangeApplyRejection.PLAN_NOT_FOUND))
            }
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
