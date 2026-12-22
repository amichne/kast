package io.github.amichne.kast.cli

import io.github.amichne.kast.protocol.contract.CanonicalOperation
import io.github.amichne.kast.protocol.contract.ChangeApplyRecoveryReason
import io.github.amichne.kast.protocol.contract.ChangeApplyUnverifiedReason
import kotlinx.serialization.json.JsonObject

/** Schema projection preserves every write-effect state and its finite failure vocabulary. */
internal fun changeApplicationDocumentSchema(operation: CanonicalOperation): JsonObject {
    return unionSchema(
        operationOutcomeVariant(operation, "COMPLETE", verifiedApplicationProperties()),
        operationOutcomeVariant(
            operation,
            "PARTIAL",
            unverifiedApplicationProperties() +
                ServerSchemaProperty(
                    "qualification",
                    constantSchema("APPLIED_UNVERIFIED", "Observed unverified write."),
                ),
        ),
        operationOutcomeVariant(
            operation,
            "PARTIAL",
            compilerRejectedApplicationProperties() +
                ServerSchemaProperty(
                    "qualification",
                    constantSchema("APPLIED_UNVERIFIED", "Observed unverified write."),
                ),
        ),
        operationOutcomeVariant(
            operation,
            "PARTIAL",
            recoveryApplicationProperties() +
                ServerSchemaProperty("qualification", constantSchema("RECOVERY_REQUIRED", "Write requires recovery.")),
        ),
        operationOutcomeVariant(
            operation,
            "REJECTED",
            ServerSchemaProperty("reason", textSchema("Closed rejection reason.")),
        ),
    )
}

private fun verifiedApplicationProperties(): List<ServerSchemaProperty> =
    listOf(
        ServerSchemaProperty("state", constantSchema("VERIFIED", "Verified write effect.")),
        ServerSchemaProperty("receipt_identity", textSchema("Verified change receipt identity.")),
        ServerSchemaProperty("changes", changeFilePreviewsSchema()),
    )

private fun unverifiedApplicationProperties(): List<ServerSchemaProperty> =
    listOf(
        ServerSchemaProperty("state", constantSchema("APPLIED_UNVERIFIED", "Write observed without verified receipt.")),
        ServerSchemaProperty("plan_identity", textSchema("Exact change plan identity.")),
        ServerSchemaProperty("changes", changeFilePreviewsSchema()),
        ServerSchemaProperty(
            "reason",
            enumSchema(
                ChangeApplyUnverifiedReason.entries.map { it.name },
                "Closed verification failure.",
            ),
        ),
    )

private fun compilerRejectedApplicationProperties(): List<ServerSchemaProperty> =
    listOf(
        ServerSchemaProperty("state", constantSchema("COMPILER_REJECTED", "The edited file has compiler errors.")),
        ServerSchemaProperty("plan_identity", textSchema("Exact change plan identity.")),
        ServerSchemaProperty("changes", changeFilePreviewsSchema()),
        ServerSchemaProperty("compiler_errors", compilerErrorsSchema()),
        ServerSchemaProperty(
            "compiler_error_count",
            integerSchema(minimum = 1, description = "Count of all compiler errors in the file."),
        ),
    )

private fun recoveryApplicationProperties(): List<ServerSchemaProperty> =
    listOf(
        ServerSchemaProperty("state", constantSchema("RECOVERY_REQUIRED", "Write requires reconciliation.")),
        ServerSchemaProperty("plan_identity", textSchema("Exact change plan identity.")),
        ServerSchemaProperty("changes", changeFilePreviewsSchema()),
        ServerSchemaProperty(
            "reason",
            enumSchema(
                ChangeApplyRecoveryReason.entries.map { it.name },
                "Closed recovery reason.",
            ),
        ),
    )
