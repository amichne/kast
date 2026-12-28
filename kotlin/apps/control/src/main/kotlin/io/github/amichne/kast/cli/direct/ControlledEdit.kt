@file:OptIn(kotlinx.serialization.ExperimentalSerializationApi::class)

package io.github.amichne.kast.cli.direct

import io.github.amichne.kast.cli.CliExit
import io.github.amichne.kast.cli.ide.HostCliCapabilities
import io.github.amichne.kast.cli.ide.executeChange
import io.github.amichne.kast.coordinator.DaemonChangeAction
import io.github.amichne.kast.coordinator.query.AdmittedPublicTool
import io.github.amichne.kast.coordinator.query.PublicToolCanonical
import io.github.amichne.kast.distribution.managed.CanonicalRootDiscovery
import io.github.amichne.kast.protocol.contract.ChangeApplyRequest
import io.github.amichne.kast.protocol.contract.ChangePhaseFailure
import io.github.amichne.kast.protocol.contract.ChangePlanRequest
import io.github.amichne.kast.protocol.contract.ChangeRecoverRequest
import io.github.amichne.kast.protocol.contract.ChangeRejection
import io.github.amichne.kast.protocol.contract.ChangeRunDocument
import io.github.amichne.kast.protocol.contract.ChangeRunError
import io.github.amichne.kast.protocol.contract.ChangeRunExplanation
import io.github.amichne.kast.protocol.contract.ChangeSourceState
import io.github.amichne.kast.protocol.contract.ProtocolText
import io.github.amichne.kast.protocol.registry.OperationExecutionBudget
import io.github.amichne.kast.protocol.registry.PublicToolIdentity
import io.github.amichne.kast.protocol.wire.presentation.ChangeRecoveryCliState
import io.github.amichne.kast.protocol.wire.presentation.ChangeRunCliDocuments
import java.nio.file.Path
import kotlinx.coroutines.CancellationException
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.SerializationException
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.decodeFromJsonElement

/** One controlled edit; native plan, write, verification, and recovery remain separate effects. */
internal class ControlledEdit(
    private val root: () -> CanonicalRootDiscovery,
    private val operation: (DaemonChangeAction.EditStep) -> CliExit,
) {
    fun invoke(admitted: AdmittedPublicTool): CliExit = invokeFull(admitted).present(admitted.outputDetail)

    private fun invokeFull(admitted: AdmittedPublicTool): CliExit {
        require(admitted.identity in setOf(PublicToolIdentity.ADD_DECLARATION, PublicToolIdentity.REPLACE_BODY))
        val request = (admitted.canonical as PublicToolCanonical.Change).request
        val planned = operation(DaemonChangeAction.Plan(ChangePlanRequest(request.intent)))
        val planDocument = document(planned)
        if (planDocument == null)
            return rejected(
                ChangeRejection.PLANNING_REJECTED,
                planningPhaseFailure(ChangePhaseFailure.REPLY_MISSING),
            )
        if (planned !is CliExit.Complete && planned !is CliExit.Qualified)
            return rejected(
                ChangeRejection.PLANNING_REJECTED,
                explainPlanRejection(planDocument, root),
                plan = planDocument,
            )
        val unrecognized = planningPhaseFailure(ChangePhaseFailure.REPLY_UNRECOGNIZED)
        val plan =
            try {
                changeJson.decodeFromJsonElement<EditStoredPlan>(planDocument)
            } catch (_: SerializationException) {
                return rejected(ChangeRejection.PLANNING_REJECTED, unrecognized, plan = planDocument)
            }
        if (plan.status != EditPlanStatus.COMPLETE || !editIdentity.matches(plan.planIdentity.value))
            return rejected(ChangeRejection.PLANNING_REJECTED, unrecognized, plan = planDocument)

        return apply(plan.planIdentity, planDocument)
    }

    private fun apply(identity: ProtocolText, planDocument: JsonObject): CliExit {
        val applied =
            try {
                operation(DaemonChangeAction.Apply(ChangeApplyRequest(identity)))
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: RuntimeException) {
                return recover(identity, planDocument, null, applicationPhaseFailure(ChangePhaseFailure.REPLY_MISSING))
            }
        val application = document(applied)
        if (application == null)
            return recover(identity, planDocument, null, applicationPhaseFailure(ChangePhaseFailure.REPLY_MISSING))
        if (applied is CliExit.OperationRejected)
            return rejected(
                ChangeRejection.APPLY_REJECTED,
                explainApplyRejection(application),
                identity.value,
                planDocument,
                application,
            )
        val unrecognized = applicationPhaseFailure(ChangePhaseFailure.REPLY_UNRECOGNIZED)
        val state =
            try {
                changeJson.decodeFromJsonElement<EditApplicationState>(application)
            } catch (_: SerializationException) {
                return recover(identity, planDocument, application, unrecognized)
            }
        return when (state) {
            is EditApplicationState.Verified ->
                if (applied is CliExit.Complete && state.status == EditApplicationStatus.COMPLETE)
                    CliExit.Complete(
                        ChangeRunCliDocuments.project(
                            ChangeRunDocument.Complete(identity.value, planDocument, application)
                        )
                    )
                else recover(identity, planDocument, application, unrecognized)
            is EditApplicationState.AppliedUnverified ->
                recover(identity, planDocument, application) { source ->
                    ChangeRunExplanation.Verification(state.reason, source)
                }
            is EditApplicationState.CompilerRejected -> recover(identity, planDocument, application, state.explain())
            is EditApplicationState.RecoveryRequired ->
                recover(identity, planDocument, application) { source ->
                    ChangeRunExplanation.Write(state.reason, source)
                }
        }
    }

    private fun recover(
        identity: ProtocolText,
        plan: JsonObject,
        application: JsonObject?,
        explain: (ChangeSourceState) -> ChangeRunExplanation,
    ): CliExit {
        val recovered = recoverObservation { operation(DaemonChangeAction.Recover(ChangeRecoverRequest(identity))) }
        val recovery = recovered?.let(::document)
        val resolved =
            if (recovered !is CliExit.Complete || recovery == null) false
            else
                try {
                    val state = changeJson.decodeFromJsonElement<EditRecoveryState>(recovery)
                    state.status == EditRecoveryStatus.COMPLETE &&
                        state.state in setOf(ChangeRecoveryCliState.PRIOR_STATE, ChangeRecoveryCliState.ROLLED_BACK)
                } catch (_: SerializationException) {
                    false
                }
        return CliExit.OperationRejected(
            ChangeRunCliDocuments.project(
                ChangeRunDocument.Rejected(
                    ChangeRunError(
                        if (resolved) ChangeRejection.APPLY_UNVERIFIED else ChangeRejection.RECOVERY_UNAVAILABLE,
                        explain(if (resolved) ChangeSourceState.RESTORED else ChangeSourceState.UNCONFIRMED),
                        identity.value,
                        plan,
                        application,
                        recovery,
                    )
                )
            )
        )
    }

    private fun <T> recoverObservation(observe: () -> T): T? =
        try {
            observe()
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: RuntimeException) {
            null
        }

    private fun document(exit: CliExit): JsonObject? = runCatching {
        changeJson.parseToJsonElement(exit.document.value) as? JsonObject
    }
        .getOrNull()

    private fun rejected(
        failure: ChangeRejection,
        explanation: ChangeRunExplanation,
        identity: String? = null,
        plan: JsonObject? = null,
        application: JsonObject? = null,
    ): CliExit.OperationRejected =
        CliExit.OperationRejected(
            ChangeRunCliDocuments.project(
                ChangeRunDocument.Rejected(ChangeRunError(failure, explanation, identity, plan, application))
            )
        )

    companion object {
        fun installed(
            root: Path,
            capabilities: HostCliCapabilities,
        ): ControlledEdit =
            ControlledEdit({ capabilities.roots.discover(root) }) { change ->
                observeControlledEdit(change.phase()) { executeChange(change, root, capabilities) }
            }
    }
}

/** The identity that the plan of an edit gives, and that a restore of the edit takes. */
internal val editIdentity = Regex("plan:[0-9a-f]{64}")

internal enum class ControlledEditPhase {
    PLAN,
    APPLY,
    RECOVER,
}

internal fun DaemonChangeAction.EditStep.phase(): ControlledEditPhase =
    when (this) {
        is DaemonChangeAction.Plan -> ControlledEditPhase.PLAN
        is DaemonChangeAction.Apply -> ControlledEditPhase.APPLY
        is DaemonChangeAction.Recover -> ControlledEditPhase.RECOVER
    }

@Serializable
private data class EditStoredPlan(
    val status: EditPlanStatus,
    @SerialName("plan_identity") val planIdentity: ProtocolText,
)

@Serializable
private enum class EditPlanStatus {
    COMPLETE,
    PARTIAL,
}

@Serializable private data class EditRecoveryState(val status: EditRecoveryStatus, val state: ChangeRecoveryCliState)

@Serializable
private enum class EditRecoveryStatus {
    COMPLETE,
    PARTIAL,
    REJECTED,
}

internal val changeJson = Json {
    encodeDefaults = true
    ignoreUnknownKeys = true
}

internal enum class ControlledEditOutcome {
    STARTED,
    RETURNED,
    CANCELLED,
    FAILED,
}

internal data class ControlledEditObservation(
    val phase: ControlledEditPhase,
    val outcome: ControlledEditOutcome,
    val elapsedNanos: Long,
)

internal inline fun <T> observeControlledEdit(
    phase: ControlledEditPhase,
    clock: () -> Long = System::nanoTime,
    publish: (ControlledEditObservation) -> Unit = ::logControlledEdit,
    block: () -> T,
): T {
    val started = clock()
    publish(ControlledEditObservation(phase, ControlledEditOutcome.STARTED, 0))
    var outcome = ControlledEditOutcome.FAILED
    try {
        return block().also { outcome = ControlledEditOutcome.RETURNED }
    } catch (cancelled: CancellationException) {
        outcome = ControlledEditOutcome.CANCELLED
        throw cancelled
    } finally {
        publish(ControlledEditObservation(phase, outcome, (clock() - started).coerceAtLeast(0)))
    }
}

internal fun logControlledEdit(value: ControlledEditObservation) {
    System.err.println(
        "kast_change stage=${value.phase.name} outcome=${value.outcome.name}" +
            " elapsedNanos=${value.elapsedNanos} deadlineMs=${OperationExecutionBudget.SEMANTIC_READ.operation.value}"
    )
}
