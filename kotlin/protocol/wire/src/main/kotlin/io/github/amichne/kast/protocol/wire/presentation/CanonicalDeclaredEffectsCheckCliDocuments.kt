@file:OptIn(kotlinx.serialization.ExperimentalSerializationApi::class)

package io.github.amichne.kast.protocol.wire.presentation

import io.github.amichne.kast.kernel.OperationOutcome
import io.github.amichne.kast.protocol.contract.DeclaredEffectsCheckQualification
import io.github.amichne.kast.protocol.contract.DeclaredEffectsCheckRejection
import io.github.amichne.kast.protocol.contract.DeclaredEffectsCheckResult
import io.github.amichne.kast.protocol.contract.DeclaredEffectsCheckSetDocument
import io.github.amichne.kast.protocol.contract.QueryDeclaredEffectSetFailureDocument
import kotlinx.serialization.EncodeDefault
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable

/**
 * The `kast declared-effects check` documents: every set keeps its typed outcome, and a rejection keeps its typed
 * cause.
 */
object CanonicalDeclaredEffectsCheckCliDocuments {
    val listedSerializer: kotlinx.serialization.KSerializer<*>
        get() = DeclaredEffectsCheckListedCliDocument.serializer()

    val rejectedSerializer: kotlinx.serialization.KSerializer<*>
        get() = DeclaredEffectsCheckRejectedCliDocument.serializer()

    fun project(
        outcome:
            OperationOutcome<
                DeclaredEffectsCheckResult,
                DeclaredEffectsCheckQualification,
                DeclaredEffectsCheckRejection,
            >
    ) =
        projectClosedOutcome(
            outcome,
            complete = { result, live ->
                listedFactory.create(
                    DeclaredEffectsCheckListedCliDocument(
                        DeclaredEffectsCheckStatus.COMPLETE,
                        result.sets.values,
                        live,
                        operation = DeclaredEffectsCheckOperation.DECLARED_EFFECTS_CHECK,
                    )
                )
            },
            qualified = { result, qualification, live ->
                listedFactory.create(
                    DeclaredEffectsCheckListedCliDocument(
                        DeclaredEffectsCheckStatus.PARTIAL,
                        result.sets.values,
                        live,
                        qualification,
                        DeclaredEffectsCheckOperation.DECLARED_EFFECTS_CHECK,
                    )
                )
            },
            rejected = { rejection ->
                rejectedFactory.create(
                    DeclaredEffectsCheckRejectedCliDocument(
                        rejection.cause,
                        DeclaredEffectsCheckOperation.DECLARED_EFFECTS_CHECK,
                        DeclaredEffectsCheckRejectedStatus.REJECTED,
                    )
                )
            },
        )
}

@Serializable
private enum class DeclaredEffectsCheckStatus {
    @SerialName("complete") COMPLETE,
    @SerialName("partial") PARTIAL,
}

/** [operation] and the rejected status carry no default, so the generated schema requires them. */
@Serializable
private data class DeclaredEffectsCheckListedCliDocument(
    val status: DeclaredEffectsCheckStatus,
    val sets: List<DeclaredEffectsCheckSetDocument>,
    @EncodeDefault(EncodeDefault.Mode.NEVER) val live: LiveReadCliEvidence? = null,
    @EncodeDefault(EncodeDefault.Mode.NEVER) val qualification: DeclaredEffectsCheckQualification? = null,
    val operation: DeclaredEffectsCheckOperation,
)

@Serializable
private data class DeclaredEffectsCheckRejectedCliDocument(
    val cause: QueryDeclaredEffectSetFailureDocument,
    val operation: DeclaredEffectsCheckOperation,
    val status: DeclaredEffectsCheckRejectedStatus,
)

/** The one operation these documents answer, so the generated schema admits no other name. */
@Serializable
private enum class DeclaredEffectsCheckOperation {
    @SerialName("declared-effects.check") DECLARED_EFFECTS_CHECK
}

@Serializable
private enum class DeclaredEffectsCheckRejectedStatus {
    @SerialName("rejected") REJECTED
}

private val listedFactory = CanonicalJsonDocument.generated(DeclaredEffectsCheckListedCliDocument.serializer())
private val rejectedFactory = CanonicalJsonDocument.generated(DeclaredEffectsCheckRejectedCliDocument.serializer())
