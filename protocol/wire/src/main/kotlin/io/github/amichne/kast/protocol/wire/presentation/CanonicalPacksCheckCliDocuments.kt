@file:OptIn(kotlinx.serialization.ExperimentalSerializationApi::class)

package io.github.amichne.kast.protocol.wire.presentation

import io.github.amichne.kast.kernel.OperationOutcome
import io.github.amichne.kast.protocol.contract.PacksCheckPackDocument
import io.github.amichne.kast.protocol.contract.PacksCheckQualification
import io.github.amichne.kast.protocol.contract.PacksCheckRejection
import io.github.amichne.kast.protocol.contract.PacksCheckResult
import io.github.amichne.kast.protocol.contract.QueryCallbackEffectPackFailureDocument
import kotlinx.serialization.EncodeDefault
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable

/** The `kast packs check` documents: every pack keeps its typed outcome, and a rejection keeps its typed cause. */
object CanonicalPacksCheckCliDocuments {
    val listedSerializer: kotlinx.serialization.KSerializer<*>
        get() = PacksCheckListedCliDocument.serializer()

    val rejectedSerializer: kotlinx.serialization.KSerializer<*>
        get() = PacksCheckRejectedCliDocument.serializer()

    fun project(outcome: OperationOutcome<PacksCheckResult, PacksCheckQualification, PacksCheckRejection>) =
        projectClosedOutcome(
            outcome,
            complete = { result, live ->
                listedFactory.create(
                    PacksCheckListedCliDocument(
                        PacksCheckStatus.COMPLETE,
                        result.packs.values,
                        live,
                        operation = PacksCheckOperation.PACKS_CHECK,
                    )
                )
            },
            qualified = { result, qualification, live ->
                listedFactory.create(
                    PacksCheckListedCliDocument(
                        PacksCheckStatus.QUALIFIED,
                        result.packs.values,
                        live,
                        qualification,
                        PacksCheckOperation.PACKS_CHECK,
                    )
                )
            },
            rejected = { rejection ->
                rejectedFactory.create(
                    PacksCheckRejectedCliDocument(
                        rejection.cause,
                        PacksCheckOperation.PACKS_CHECK,
                        PacksCheckRejectedStatus.REJECTED,
                    )
                )
            },
        )
}

@Serializable
private enum class PacksCheckStatus {
    @SerialName("complete") COMPLETE,
    @SerialName("qualified") QUALIFIED,
}

/** [operation] and the rejected status carry no default, so the generated schema requires them. */
@Serializable
private data class PacksCheckListedCliDocument(
    val status: PacksCheckStatus,
    val packs: List<PacksCheckPackDocument>,
    @EncodeDefault(EncodeDefault.Mode.NEVER) val live: LiveReadCliEvidence? = null,
    @EncodeDefault(EncodeDefault.Mode.NEVER) val qualification: PacksCheckQualification? = null,
    val operation: PacksCheckOperation,
)

@Serializable
private data class PacksCheckRejectedCliDocument(
    val cause: QueryCallbackEffectPackFailureDocument,
    val operation: PacksCheckOperation,
    val status: PacksCheckRejectedStatus,
)

/** The one operation these documents answer, so the generated schema admits no other name. */
@Serializable
private enum class PacksCheckOperation {
    @SerialName("packs.check") PACKS_CHECK
}

@Serializable
private enum class PacksCheckRejectedStatus {
    @SerialName("rejected") REJECTED
}

private val listedFactory = CanonicalJsonDocument.generated(PacksCheckListedCliDocument.serializer())
private val rejectedFactory = CanonicalJsonDocument.generated(PacksCheckRejectedCliDocument.serializer())
