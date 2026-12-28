package io.github.amichne.kast.symbol.intellij

import io.github.amichne.kast.symbol.contract.SymbolDiscoveryConstraints
import io.github.amichne.kast.symbol.contract.SymbolSearchScope
import io.github.amichne.kast.workspace.intellij.read.IntellijReadObservation
import io.github.amichne.kast.workspace.intellij.read.IntellijSemanticSourceFileAdmission
import java.nio.file.Path

/** The search scopes of one bound host. Each scope admits only the source that the host admits. */
internal class BoundSearchScopes(
    private val fileAdmission: IntellijSemanticSourceFileAdmission,
    private val observation: IntellijReadObservation,
) {
    fun query(scope: SymbolSearchScope, constraints: SymbolDiscoveryConstraints): IntellijSearchScopeQueryAdapter {
        val admits = { path: Path -> fileAdmission.admits(path, constraints.sourceSets, scope.generatedSources) }
        return IntellijSearchScopeQueryAdapter(
            IntellijSearchScopeCompiler(
                constraints = constraints,
                sourceRootAdmission = admits,
                observation = observation,
                fileAdmission = admits,
            )
        )
    }
}
