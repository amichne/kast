package io.github.amichne.kast.cli

import kotlinx.serialization.Serializable
import kotlinx.serialization.json.JsonElement

@Serializable
internal data class InstalledHostedBootstrapDocument(
    val schemaVersion: Int,
    val policy: String,
    val tools: List<InstalledHostedToolDocument>,
)

@Serializable
internal data class InstalledHostedToolDocument(
    val operationId: String,
    val name: String,
    val description: String,
    val deferLoading: Boolean,
    val effect: String,
    val approvalPolicy: String,
    val executionBudget: InstalledServerExecutionBudgetDocument,
    val inputSchema: JsonElement,
    val outputSchema: JsonElement,
)

@Serializable
internal data class InstalledServerExecutionBudgetDocument(
    val readinessMillis: Long,
    val operationMillis: Long,
)
