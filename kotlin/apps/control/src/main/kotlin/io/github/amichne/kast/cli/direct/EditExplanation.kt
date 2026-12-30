@file:OptIn(kotlinx.serialization.ExperimentalSerializationApi::class)

package io.github.amichne.kast.cli.direct

import io.github.amichne.kast.distribution.managed.CanonicalRootDiscovery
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
import io.github.amichne.kast.protocol.contract.HostedEndpointFailure
import io.github.amichne.kast.protocol.contract.QueryUnimportedSourceRootsDocument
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

/** The Host answer when it could not get the evidence that a plan needs. */
@Serializable private data class EditEvidenceRejection(val detail: EditPlanningEvidence)

/** The Host answer when it refused a phase before it started. */
@Serializable private data class EditHostRefusal(val failure: HostedEndpointFailure)

@Serializable private data class EditPlanningEvidence(val cause: EditPlanningCause)

@Serializable
private sealed interface EditPlanningCause {
    /** The plan needs source roots which the IDE never imported. */
    @Serializable
    @SerialName("SOURCE_ROOTS_NOT_IMPORTED")
    data class SourceRootsNotImported(val roots: List<String>) : EditPlanningCause

    @Serializable @SerialName("DIAGNOSTIC_REJECTED") data object DiagnosticRejected : EditPlanningCause

    @Serializable @SerialName("DIAGNOSTIC_INCOMPLETE") data object DiagnosticIncomplete : EditPlanningCause
}

/** A canonical reason explains itself. [root] is read only when the reply names unimported source roots. */
internal fun explainPlanRejection(document: JsonObject, root: () -> CanonicalRootDiscovery): ChangeRunExplanation =
    try {
        ChangeRunExplanation.Planning(changeJson.decodeFromJsonElement<EditPlanRejection>(document).reason)
    } catch (_: SerializationException) {
        explainMissingEvidence(document, root)
    }

private fun explainMissingEvidence(document: JsonObject, root: () -> CanonicalRootDiscovery): ChangeRunExplanation {
    val cause =
        try {
            changeJson.decodeFromJsonElement<EditEvidenceRejection>(document).detail.cause
        } catch (_: SerializationException) {
            return explainHostRefusal(document, ChangeRunPhase.PLANNING, ChangeSourceState.UNCHANGED)
        }
    return when (cause) {
        is EditPlanningCause.SourceRootsNotImported -> explainUnimportedRoots(cause.roots, root)
        EditPlanningCause.DiagnosticRejected,
        EditPlanningCause.DiagnosticIncomplete ->
            ChangeRunExplanation.Planning(ChangePlanRejection.DIAGNOSTIC_CHECK_REQUIRED)
    }
}

private fun explainUnimportedRoots(roots: List<String>, root: () -> CanonicalRootDiscovery): ChangeRunExplanation {
    return when (val workspace = root()) {
        is CanonicalRootDiscovery.Discovered ->
            when (val named = QueryUnimportedSourceRootsDocument.of(workspace.root.path.toString(), roots)) {
                is Refinement.Refined -> ChangeRunExplanation.Phase(named.value)
                is Refinement.Rejected -> planningPhaseFailure(ChangePhaseFailure.REPLY_UNRECOGNIZED)
            }
        is CanonicalRootDiscovery.Rejected -> planningPhaseFailure(ChangePhaseFailure.REPLY_UNRECOGNIZED)
    }
}

internal fun explainApplyRejection(document: JsonObject): ChangeRunExplanation =
    try {
        ChangeRunExplanation.Application(changeJson.decodeFromJsonElement<EditApplyRejection>(document).reason)
    } catch (_: SerializationException) {
        explainHostRefusal(document, ChangeRunPhase.APPLICATION, ChangeSourceState.UNCONFIRMED)
    }

/** [otherwise] is what the source holds after a reply that does not name its own cause. */
private fun explainHostRefusal(
    document: JsonObject,
    phase: ChangeRunPhase,
    otherwise: ChangeSourceState,
): ChangeRunExplanation {
    val unrecognized = ChangeRunExplanation.Phase(phase, ChangePhaseFailure.REPLY_UNRECOGNIZED, otherwise)
    val refusal =
        try {
            changeJson.decodeFromJsonElement<EditHostRefusal>(document)
        } catch (_: SerializationException) {
            return unrecognized
        }
    return when (refusal.failure) {
        HostedEndpointFailure.MODEL_REFRESH_REQUIRED -> ChangeRunExplanation.ModelRefresh(phase)
        HostedEndpointFailure.ADMISSION_CAPACITY_EXCEEDED,
        HostedEndpointFailure.ADMISSION_DEADLINE_EXCEEDED,
        HostedEndpointFailure.INVALID_REQUEST,
        HostedEndpointFailure.REQUEST_TOO_LARGE,
        HostedEndpointFailure.REQUEST_INCOMPLETE,
        HostedEndpointFailure.IO_UNAVAILABLE,
        HostedEndpointFailure.DEADLINE_EXCEEDED,
        HostedEndpointFailure.WRONG_ROOT,
        HostedEndpointFailure.OWNERSHIP_CONFLICT,
        HostedEndpointFailure.DIRECTORY_REJECTED,
        HostedEndpointFailure.SOCKET_UNAVAILABLE,
        HostedEndpointFailure.PLATFORM_UNAVAILABLE,
        HostedEndpointFailure.UNSAVED_DOCUMENTS,
        HostedEndpointFailure.RESPONSE_REJECTED,
        HostedEndpointFailure.RESULT_TOO_LARGE,
        HostedEndpointFailure.APPROVAL_UNAVAILABLE,
        HostedEndpointFailure.APPROVAL_REJECTED -> unrecognized
    }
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
