@file:OptIn(kotlinx.serialization.ExperimentalSerializationApi::class)

package io.github.amichne.kast.cli.direct

import io.github.amichne.kast.kernel.Refinement
import io.github.amichne.kast.protocol.contract.ChangeApplyRecoveryReason
import io.github.amichne.kast.protocol.contract.ChangeApplyRejection
import io.github.amichne.kast.protocol.contract.ChangeApplyUnverifiedReason
import io.github.amichne.kast.protocol.contract.ChangeCompilerErrorDocument
import io.github.amichne.kast.protocol.contract.ChangeCompilerErrors
import io.github.amichne.kast.protocol.contract.ChangePhaseFailure
import io.github.amichne.kast.protocol.contract.ChangePlanRejection
import io.github.amichne.kast.protocol.contract.ChangeRunExplanation
import io.github.amichne.kast.protocol.contract.ChangeRunPhase
import io.github.amichne.kast.protocol.contract.ChangeSourceState
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.SerializationException
import kotlinx.serialization.json.JsonClassDiscriminator
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.decodeFromJsonElement

/** The application document in the shape that decides between a receipt, an explanation and recovery. */
@Serializable
@JsonClassDiscriminator("state")
internal sealed interface EditApplicationState {
    @Serializable @SerialName("VERIFIED") data class Verified(val status: EditApplicationStatus) : EditApplicationState

    @Serializable
    @SerialName("APPLIED_UNVERIFIED")
    data class AppliedUnverified(val reason: ChangeApplyUnverifiedReason) : EditApplicationState

    @Serializable
    @SerialName("COMPILER_REJECTED")
    data class CompilerRejected(
        @SerialName("compiler_errors") val errors: List<ChangeCompilerErrorDocument>,
        @SerialName("compiler_error_count") val count: Int,
    ) : EditApplicationState

    @Serializable
    @SerialName("RECOVERY_REQUIRED")
    data class RecoveryRequired(val reason: ChangeApplyRecoveryReason) : EditApplicationState
}

@Serializable
internal enum class EditApplicationStatus {
    COMPLETE,
    PARTIAL,
}

@Serializable private data class EditPlanRejection(val reason: ChangePlanRejection)

@Serializable private data class EditApplyRejection(val reason: ChangeApplyRejection)

internal fun explainPlanRejection(document: JsonObject): ChangeRunExplanation =
    try {
        ChangeRunExplanation.Planning(changeJson.decodeFromJsonElement<EditPlanRejection>(document).reason)
    } catch (_: SerializationException) {
        planningPhaseFailure(ChangePhaseFailure.REPLY_UNRECOGNIZED)
    }

internal fun explainApplyRejection(document: JsonObject): ChangeRunExplanation =
    try {
        ChangeRunExplanation.Application(changeJson.decodeFromJsonElement<EditApplyRejection>(document).reason)
    } catch (_: SerializationException) {
        applicationPhaseFailure(ChangePhaseFailure.REPLY_UNRECOGNIZED)(ChangeSourceState.UNCONFIRMED)
    }

internal fun planningPhaseFailure(reason: ChangePhaseFailure): ChangeRunExplanation =
    ChangeRunExplanation.Phase(ChangeRunPhase.PLANNING, reason, ChangeSourceState.UNCHANGED)

internal fun applicationPhaseFailure(reason: ChangePhaseFailure): (ChangeSourceState) -> ChangeRunExplanation =
    { source ->
        ChangeRunExplanation.Phase(ChangeRunPhase.APPLICATION, reason, source)
    }

/** A reply that breaks the compiler error contract explains nothing by itself. */
internal fun EditApplicationState.CompilerRejected.explain(): (ChangeSourceState) -> ChangeRunExplanation =
    when (val admitted = ChangeCompilerErrors.admitDocuments(errors, count)) {
        is Refinement.Refined -> { source ->
            ChangeRunExplanation.Compilation(admitted.value, source)
        }
        is Refinement.Rejected -> applicationPhaseFailure(ChangePhaseFailure.REPLY_UNRECOGNIZED)
    }
