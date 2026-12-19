@file:OptIn(kotlinx.serialization.ExperimentalSerializationApi::class)

package io.github.amichne.kast.cli.direct

import io.github.amichne.kast.appserver.query.AdmittedPublicTool
import io.github.amichne.kast.appserver.query.PublicToolCanonical
import io.github.amichne.kast.cli.CliExit
import io.github.amichne.kast.cli.command.CliRequestDocumentInput
import io.github.amichne.kast.cli.ide.ExistingIdeCliCapabilities
import io.github.amichne.kast.cli.ide.executeExistingIdeCli
import io.github.amichne.kast.protocol.contract.ChangePlanRequest
import io.github.amichne.kast.protocol.contract.ChangeRejection
import io.github.amichne.kast.protocol.contract.ChangeRunDocument
import io.github.amichne.kast.protocol.contract.ChangeRunError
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
import kotlinx.serialization.json.encodeToJsonElement
import kotlinx.serialization.json.jsonObject

/** One controlled edit; native plan, write, verification, and recovery remain separate effects. */
internal class ControlledEdit(private val operation: (ControlledEditPhase, JsonObject) -> CliExit) {
    fun invoke(admitted: AdmittedPublicTool): CliExit = invokeFull(admitted).present(admitted.outputDetail)

    private fun invokeFull(admitted: AdmittedPublicTool): CliExit {
        require(admitted.identity in setOf(PublicToolIdentity.ADD_DECLARATION, PublicToolIdentity.REPLACE_BODY))
        val request = (admitted.canonical as PublicToolCanonical.Change).request
        val planArguments =
            changeJson.encodeToJsonElement(ChangePlanRequest.serializer(), ChangePlanRequest(request.intent)).jsonObject
        val planned = operation(ControlledEditPhase.PLAN, planArguments)
        val planDocument = document(planned) ?: return rejected(ChangeRejection.PLANNING_REJECTED)
        if (planned !is CliExit.Complete && planned !is CliExit.Qualified)
            return rejected(ChangeRejection.PLANNING_REJECTED, plan = planDocument)
        val plan =
            try {
                changeJson.decodeFromJsonElement<EditStoredPlan>(planDocument)
            } catch (_: SerializationException) {
                return rejected(ChangeRejection.PLANNING_REJECTED, plan = planDocument)
            }
        if (plan.status != EditPlanStatus.COMPLETE || !PLAN_ID.matches(plan.planIdentity))
            return rejected(ChangeRejection.PLANNING_REJECTED, plan = planDocument)

        return apply(plan.planIdentity, planDocument)
    }

    private fun apply(identity: String, planDocument: JsonObject): CliExit {
        val applied =
            try {
                operation(ControlledEditPhase.APPLY, planIdentityArguments(identity))
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: RuntimeException) {
                return recover(identity, planDocument, null)
            }
        val application = document(applied) ?: return recover(identity, planDocument, null)
        if (applied is CliExit.OperationRejected)
            return rejected(ChangeRejection.APPLY_REJECTED, identity, planDocument, application)
        val state =
            try {
                changeJson.decodeFromJsonElement<EditApplicationState>(application)
            } catch (_: SerializationException) {
                return recover(identity, planDocument, application)
            }
        if (
            applied is CliExit.Complete &&
                state.status == EditApplicationStatus.COMPLETE &&
                state.state == EditApplicationOutcome.VERIFIED
        )
            return CliExit.Complete(
                ChangeRunCliDocuments.project(ChangeRunDocument.Complete(identity, planDocument, application))
            )
        return recover(identity, planDocument, application)
    }

    private fun recover(
        identity: String,
        plan: JsonObject,
        application: JsonObject?,
    ): CliExit {
        val recovered = recoverObservation { operation(ControlledEditPhase.RECOVER, planIdentityArguments(identity)) }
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
                        identity,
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
        identity: String? = null,
        plan: JsonObject? = null,
        application: JsonObject? = null,
    ): CliExit.OperationRejected =
        CliExit.OperationRejected(
            ChangeRunCliDocuments.project(
                ChangeRunDocument.Rejected(ChangeRunError(failure, identity, plan, application))
            )
        )

    companion object {
        private val PLAN_ID = Regex("plan:[0-9a-f]{64}")

        fun installed(
            root: Path,
            capabilities: ExistingIdeCliCapabilities,
        ): ControlledEdit =
            ControlledEdit({ phase, arguments ->
                val argv =
                    when (phase) {
                        ControlledEditPhase.PLAN -> listOf("change", "plan")
                        ControlledEditPhase.APPLY -> listOf("change", "apply")
                        ControlledEditPhase.RECOVER -> listOf("change", "recover")
                    }
                observeControlledEdit(phase) {
                    executeExistingIdeCli(
                        argv = argv,
                        start = root,
                        capabilities = capabilities,
                        requestInput =
                            CliRequestDocumentInput.Provided(
                                changeJson.encodeToString(JsonObject.serializer(), arguments)
                            ),
                    )
                }
            })
    }
}

internal enum class ControlledEditPhase {
    PLAN,
    APPLY,
    RECOVER,
}

@Serializable private data class EditPlanIdentityInput(val planIdentity: String)

private fun planIdentityArguments(identity: String): JsonObject =
    changeJson.encodeToJsonElement(EditPlanIdentityInput(identity)) as JsonObject

@Serializable private data class EditStoredPlan(val status: EditPlanStatus, val planIdentity: String)

@Serializable
private enum class EditPlanStatus {
    @SerialName("complete") COMPLETE,
    @SerialName("partial") PARTIAL,
}

@Serializable
private data class EditApplicationState(val status: EditApplicationStatus, val state: EditApplicationOutcome)

@Serializable
private enum class EditApplicationStatus {
    @SerialName("complete") COMPLETE,
    @SerialName("partial") PARTIAL,
}

@Serializable
private enum class EditApplicationOutcome {
    @SerialName("verified") VERIFIED,
    @SerialName("applied_unverified") APPLIED_UNVERIFIED,
    @SerialName("recovery_required") RECOVERY_REQUIRED,
}

@Serializable private data class EditRecoveryState(val status: EditRecoveryStatus, val state: ChangeRecoveryCliState)

@Serializable
private enum class EditRecoveryStatus {
    @SerialName("complete") COMPLETE,
    @SerialName("partial") PARTIAL,
    @SerialName("rejected") REJECTED,
}

private val changeJson = Json {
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
