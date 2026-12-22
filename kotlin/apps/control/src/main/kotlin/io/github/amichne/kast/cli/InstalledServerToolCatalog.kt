package io.github.amichne.kast.cli

import io.github.amichne.kast.appserver.query.PublicToolContract
import io.github.amichne.kast.protocol.registry.AgentToolDefinition
import io.github.amichne.kast.protocol.registry.AgentToolInputBinding
import io.github.amichne.kast.protocol.registry.CanonicalAgentToolDefinitions
import io.github.amichne.kast.protocol.registry.HostedToolLoading
import io.github.amichne.kast.protocol.registry.OperationExecutionBudget
import io.github.amichne.kast.protocol.registry.PUBLIC_TOOL_CONTRACT_VERSION

internal const val MAXIMUM_PROTOCOL_TEXT_LENGTH = 1_048_576
internal const val MAXIMUM_WORKSPACE_FILE_LENGTH = 4_096
internal const val MAXIMUM_PROTOCOL_COUNT = 1_000

internal const val SERVER_PROJECTION_SCHEMA_VERSION = 24

/** The canonical hosted contracts of the packaged provider catalog. */
internal fun installedHostedBootstrap(): InstalledHostedBootstrapDocument {
    return InstalledHostedBootstrapDocument(
        schemaVersion = PUBLIC_TOOL_CONTRACT_VERSION,
        policy = CanonicalAgentToolDefinitions.policy.text,
        tools = CanonicalAgentToolDefinitions.all.map(AgentToolDefinition::hostedDocument),
    )
}

private fun AgentToolDefinition.hostedDocument(): InstalledHostedToolDocument =
    InstalledHostedToolDocument(
        operationId = operation.id.value,
        name = name.value,
        description = description.value,
        deferLoading = loading == HostedToolLoading.DEFERRED,
        effect = operation.effect.name.lowercase(),
        approvalPolicy = approval.name.lowercase(),
        executionBudget =
            InstalledServerExecutionBudgetDocument(
                readinessMillis = OperationExecutionBudget.WORKSPACE_READINESS.value,
                operationMillis = OperationExecutionBudget.forOperation(operation.operation).operation.value,
            ),
        inputSchema =
            when (val input = inputBinding) {
                is AgentToolInputBinding.Facade -> PublicToolContract.parameters(input.identity)
                AgentToolInputBinding.Canonical ->
                    generatedHostedRequestSchema(
                        io.github.amichne.kast.appserver.query.WorkspaceLifecycleToolInput.serializer(),
                        operation.hostedVariants,
                    )
            },
        outputSchema =
            when (val input = inputBinding) {
                is AgentToolInputBinding.Facade -> installedPublicToolOutputSchema(input.identity)
                AgentToolInputBinding.Canonical -> installedServerOutputSchema(operation.operation)
            },
    )
