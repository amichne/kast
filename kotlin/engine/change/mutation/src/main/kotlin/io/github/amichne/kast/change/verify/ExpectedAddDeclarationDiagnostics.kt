package io.github.amichne.kast.change.verify

import io.github.amichne.kast.symbol.contract.CanonicalWorkspaceFilePath
import io.github.amichne.kast.workspace.contract.SemanticReadAuthority

/** The read authority and the exact planned file scopes that the diagnostics after the write must have. */
internal data class ExpectedAddDeclarationDiagnostics(
    val authority: SemanticReadAuthority,
    val scopes: List<Set<CanonicalWorkspaceFilePath>>,
)
