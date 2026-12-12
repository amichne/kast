package io.github.amichne.kast.change.verify

import io.github.amichne.kast.change.contract.ChangePlanIdentity
import io.github.amichne.kast.change.contract.LiveChangePlan

enum class LiveChangeReceiptStoreFailure {
    STORAGE_UNAVAILABLE,
    IDENTITY_COLLISION,
    CORRUPT_RECORD,
    VERSION_UNSUPPORTED,
}

sealed interface LiveChangeReceiptIssuance {
    data class Issued(val receipt: HistoricalLiveChangeReceipt) : LiveChangeReceiptIssuance {
        val identity: ChangeReceiptIdentity
            get() = receipt.identity
    }

    data class Rejected(val failure: LiveChangeReceiptStoreFailure) : LiveChangeReceiptIssuance
}

sealed interface LiveChangeReceiptLookup {
    data class Found(val receipt: HistoricalLiveChangeReceipt) : LiveChangeReceiptLookup {
        val identity: ChangeReceiptIdentity
            get() = receipt.identity
    }

    data object Missing : LiveChangeReceiptLookup

    data class Rejected(val failure: LiveChangeReceiptStoreFailure) : LiveChangeReceiptLookup
}

/** Only complete applied and verified proof can create a receipt; reads return historical data only. */
interface LiveChangeReceiptStore {
    fun issueReceipt(receipt: VerifiedLiveAddDeclarationReceipt): LiveChangeReceiptIssuance

    fun issueReceipt(receipt: VerifiedLiveReplaceBodyReceipt): LiveChangeReceiptIssuance

    fun loadReceipt(planIdentity: ChangePlanIdentity): LiveChangeReceiptLookup
}

fun LiveChangeReceiptIssuance.confirm(expected: ChangeReceiptIdentity): LiveChangeReceiptIssuance =
    when (this) {
        is LiveChangeReceiptIssuance.Rejected -> this
        is LiveChangeReceiptIssuance.Issued ->
            if (identity == expected) this
            else LiveChangeReceiptIssuance.Rejected(LiveChangeReceiptStoreFailure.IDENTITY_COLLISION)
    }

fun LiveChangeReceiptLookup.forPlan(expected: LiveChangePlan): LiveChangeReceiptLookup =
    when (this) {
        is LiveChangeReceiptLookup.Rejected,
        LiveChangeReceiptLookup.Missing -> this
        is LiveChangeReceiptLookup.Found ->
            if (receipt.plan.planId == expected.planId) this
            else LiveChangeReceiptLookup.Rejected(LiveChangeReceiptStoreFailure.IDENTITY_COLLISION)
    }
