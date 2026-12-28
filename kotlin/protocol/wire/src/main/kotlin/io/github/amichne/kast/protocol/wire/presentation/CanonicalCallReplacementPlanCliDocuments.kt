@file:OptIn(kotlinx.serialization.ExperimentalSerializationApi::class)

package io.github.amichne.kast.protocol.wire.presentation

import io.github.amichne.kast.kernel.OperationOutcome
import io.github.amichne.kast.protocol.contract.CallReplacementPlanQualification
import io.github.amichne.kast.protocol.contract.CallReplacementPlanRejection
import io.github.amichne.kast.protocol.contract.CallReplacementPlanResult
import kotlinx.serialization.EncodeDefault
import kotlinx.serialization.KSerializer
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable

/** The call replacement documents: the plan keeps each count and site, and a rejection keeps its typed cause. */
object CanonicalCallReplacementPlanCliDocuments {
    val plannedSerializer: KSerializer<*>
        get() = CallReplacementPlannedCliDocument.serializer()

    val rejectedSerializer: KSerializer<*>
        get() = CallReplacementRejectedCliDocument.serializer()

    fun project(
        outcome:
            OperationOutcome<
                CallReplacementPlanResult,
                CallReplacementPlanQualification,
                CallReplacementPlanRejection,
            >
    ) =
        projectClosedOutcome(
            outcome,
            complete = { plan, live ->
                plannedFactory.create(
                    CallReplacementPlannedCliDocument(
                        operation = CallReplacementPlanOperation.CALL_REPLACEMENT_PLAN,
                        status = CallReplacementPlannedStatus.COMPLETE,
                        plan = plan,
                        live = live,
                    )
                )
            },
            qualified = { plan, qualification, live ->
                plannedFactory.create(
                    CallReplacementPlannedCliDocument(
                        operation = CallReplacementPlanOperation.CALL_REPLACEMENT_PLAN,
                        status = CallReplacementPlannedStatus.PARTIAL,
                        plan = plan,
                        live = live,
                        qualification = qualification,
                    )
                )
            },
            rejected = { rejection ->
                rejectedFactory.create(
                    CallReplacementRejectedCliDocument(
                        CallReplacementPlanOperation.CALL_REPLACEMENT_PLAN,
                        CallReplacementRejectedStatus.REJECTED,
                        rejection,
                    )
                )
            },
        )
}

/** [operation] and [status] carry no default, so the generated schema requires them. */
@Serializable
private data class CallReplacementPlannedCliDocument(
    val operation: CallReplacementPlanOperation,
    val status: CallReplacementPlannedStatus,
    val plan: CallReplacementPlanResult,
    @EncodeDefault(EncodeDefault.Mode.NEVER) val live: LiveReadCliEvidence? = null,
    @EncodeDefault(EncodeDefault.Mode.NEVER) val qualification: CallReplacementPlanQualification? = null,
)

@Serializable
private data class CallReplacementRejectedCliDocument(
    val operation: CallReplacementPlanOperation,
    val status: CallReplacementRejectedStatus,
    val cause: CallReplacementPlanRejection,
)

/** The one operation these documents answer, so the generated schema admits no other name. */
@Serializable
private enum class CallReplacementPlanOperation {
    @SerialName("call-replacement.plan") CALL_REPLACEMENT_PLAN
}

@Serializable
private enum class CallReplacementPlannedStatus {
    COMPLETE,
    PARTIAL,
}

@Serializable
private enum class CallReplacementRejectedStatus {
    REJECTED
}

private val plannedFactory = CanonicalJsonDocument.generated(CallReplacementPlannedCliDocument.serializer())
private val rejectedFactory = CanonicalJsonDocument.generated(CallReplacementRejectedCliDocument.serializer())
