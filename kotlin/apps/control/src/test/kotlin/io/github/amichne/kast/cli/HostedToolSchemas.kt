package io.github.amichne.kast.cli

import io.github.amichne.kast.coordinator.query.PublicToolContract
import io.github.amichne.kast.protocol.registry.AgentToolDefinition
import io.github.amichne.kast.protocol.registry.AgentToolInputBinding
import io.github.amichne.kast.protocol.registry.CanonicalAgentToolDefinitions
import io.github.amichne.kast.protocol.registry.HostedToolLoading
import io.github.amichne.kast.protocol.registry.OperationExecutionBudget
import io.github.amichne.kast.protocol.registry.PublicToolIdentity
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.JsonElement

/** The public semantic tools with the live input and output schemas that the projection tests examine. */
internal fun hostedToolSchemas(): List<HostedToolSchemas> =
    CanonicalAgentToolDefinitions.all.flatMap { definition ->
        when (val input = definition.inputBinding) {
            is AgentToolInputBinding.Facade -> listOf(definition.schemas(input.identity))
            AgentToolInputBinding.Canonical -> emptyList()
        }
    }

@Serializable
internal data class HostedToolSchemas(
    val operationId: String,
    val name: String,
    val description: String,
    val deferLoading: Boolean,
    val effect: String,
    val approvalPolicy: String,
    val executionBudget: HostedToolBudget,
    val inputSchema: JsonElement,
    val outputSchema: JsonElement,
)

@Serializable
internal data class HostedToolBudget(
    val readinessMillis: Long,
    val operationMillis: Long,
)

private fun AgentToolDefinition.schemas(identity: PublicToolIdentity): HostedToolSchemas =
    HostedToolSchemas(
        operationId = operation.id.value,
        name = name.value,
        description = description.value,
        deferLoading = loading == HostedToolLoading.DEFERRED,
        effect = operation.effect.name.lowercase(),
        approvalPolicy = approval.name.lowercase(),
        executionBudget =
            HostedToolBudget(
                readinessMillis = OperationExecutionBudget.WORKSPACE_READINESS.value,
                operationMillis = OperationExecutionBudget.forOperation(operation.operation).operation.value,
            ),
        inputSchema = PublicToolContract.parameters(identity),
        outputSchema = installedPublicToolSemanticResultSchema(identity),
    )
