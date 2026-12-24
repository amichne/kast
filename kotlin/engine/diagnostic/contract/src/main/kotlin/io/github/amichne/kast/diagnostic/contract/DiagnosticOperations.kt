package io.github.amichne.kast.diagnostic.contract

import io.github.amichne.kast.workspace.contract.ImportedSourceRoots
import io.github.amichne.kast.workspace.contract.UnimportedSourceRoots

data class DiagnosticCheckRequest(val scope: DiagnosticScope)

enum class DiagnosticReadRejection {
    WORKSPACE_NOT_READY,
    WORKSPACE_ROOT_MISMATCH,
    STALE_GENERATION,
    WORKSPACE_INDEX_UNAVAILABLE,
    SCOPE_REJECTED,
    COMPILER_CONTRACT_VIOLATION,
}

sealed interface DiagnosticCheckResult {
    data class Complete(
        val batch: DiagnosticBatch,
        val coverage: DiagnosticCompleteCoverage,
        val imported: ImportedSourceRoots,
    ) : DiagnosticCheckResult

    data class Qualified(
        val batch: DiagnosticBatch,
        val coverage: DiagnosticIncompleteCoverage,
        val imported: ImportedSourceRoots,
    ) : DiagnosticCheckResult

    /**
     * The compiler read the files, but source in [roots] is not imported. A declaration there can add or remove a
     * finding, so [batch] proves neither an error nor its absence. Only a new workspace import clears this.
     */
    data class SourceRootsNotImported(
        val batch: DiagnosticBatch,
        val analyzedFiles: List<DiagnosticSourceFile>,
        val limitations: Set<DiagnosticLimitation>,
        val roots: UnimportedSourceRoots,
    ) : DiagnosticCheckResult

    data class Rejected(val reason: DiagnosticReadRejection) : DiagnosticCheckResult
}

/** Public operation contract for `diagnostic.check`. */
fun interface DiagnosticOperations {
    /**
     * Proof transition: `DiagnosticCheckRequest -> DiagnosticCheckResult`.
     *
     * Complete or qualified output establishes detached compiler diagnostics for the request's exact scope and semantic
     * generation, with the proof that every source root of the workspace is imported.
     * [DiagnosticCheckResult.SourceRootsNotImported] and [DiagnosticReadRejection] are the closed expected failures.
     * Raw compiler and workspace observation remain behind service ports.
     */
    suspend fun check(request: DiagnosticCheckRequest): DiagnosticCheckResult
}
