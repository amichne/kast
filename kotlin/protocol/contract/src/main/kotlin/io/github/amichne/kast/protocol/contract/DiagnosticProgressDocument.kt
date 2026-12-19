package io.github.amichne.kast.protocol.contract

import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable

/** No numeric total is asserted while the original source inventory is still being enumerated. */
@Serializable
sealed interface DiagnosticInventoryDocument {
    @Serializable @SerialName("ENUMERATING") data object Enumerating : DiagnosticInventoryDocument

    @Serializable
    @SerialName("EXHAUSTED")
    data class Exhausted(@SerialName("total_files") val totalFiles: ProtocolCount) : DiagnosticInventoryDocument
}

@Serializable
enum class DiagnosticProgressStage {
    ENUMERATION,
    ANALYSIS,
    OUTPUT,
    FINISHED,
}

@Serializable
enum class DiagnosticProgressStop {
    ENUMERATION_WORK_LIMIT,
    ENUMERATION_TIME_LIMIT,
    ENUMERATION_FILE_LIMIT,
    ANALYSIS_PENDING,
    OUTPUT_PENDING,
    RETENTION_CAPACITY_EXCEEDED,
    FINISHED,
}

@Serializable
enum class DiagnosticRetentionFailureDocument {
    CAPACITY_EXCEEDED
}

/** Cumulative coverage and stage belong to the original unchanged basis. */
@Serializable
data class DiagnosticProgressDocument(
    val stage: DiagnosticProgressStage,
    val inventory: DiagnosticInventoryDocument,
    @SerialName("analyzed_files") val analyzedFiles: List<ProtocolText>,
    @SerialName("execution_budget") val executionBudget: ExecutionBudgetReport? = null,
    val stop: DiagnosticProgressStop,
    @SerialName("known_diagnostic_count") val knownDiagnosticCount: DiagnosticKnownCountDocument,
    @SerialName("requested_path") val requestedPath: ProtocolText? = null,
)
