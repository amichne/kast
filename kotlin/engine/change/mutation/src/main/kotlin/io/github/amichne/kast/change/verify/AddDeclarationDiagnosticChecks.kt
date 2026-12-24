package io.github.amichne.kast.change.verify

import io.github.amichne.kast.diagnostic.contract.DiagnosticCheckResult
import io.github.amichne.kast.diagnostic.contract.DiagnosticSeverity

/** The diagnostic obligations of the target file after the write. */
internal fun addDeclarationDiagnosticFailures(
    expected: ExpectedAddDeclarationDiagnostics,
    diagnostics: List<DiagnosticCheckResult>,
): Set<AddDeclarationProofFailure> {
    val complete = diagnostics.mapNotNull { it as? DiagnosticCheckResult.Complete }
    return when {
        diagnostics.isEmpty() -> setOf(AddDeclarationProofFailure.DIAGNOSTIC_EVIDENCE_REQUIRED)
        complete.size != diagnostics.size -> setOf(AddDeclarationProofFailure.DIAGNOSTIC_EVIDENCE_INCOMPLETE)
        else -> completeDiagnosticFailures(expected, complete)
    }
}

private fun completeDiagnosticFailures(
    expected: ExpectedAddDeclarationDiagnostics,
    diagnostics: List<DiagnosticCheckResult.Complete>,
): Set<AddDeclarationProofFailure> {
    val failures = linkedSetOf<AddDeclarationProofFailure>()
    if (diagnostics.any { it.batch.scope.lease != expected.authority }) {
        failures += AddDeclarationProofFailure.DIAGNOSTIC_LEASE_MISMATCH
    }
    if (
        diagnostics.size != expected.scopes.size ||
            diagnostics.withIndex().any { (index, result) ->
                result.batch.scope.files.mapTo(linkedSetOf()) { it.value } !=
                    expected.scopes[index].mapTo(linkedSetOf()) { it.value }
            }
    ) {
        failures += AddDeclarationProofFailure.DIAGNOSTIC_SCOPE_MISMATCH
    }
    if (diagnostics.any { result -> result.batch.facts.any { it.severity == DiagnosticSeverity.ERROR } }) {
        failures += AddDeclarationProofFailure.COMPILER_DIAGNOSTICS_REJECTED
    }
    return failures
}
