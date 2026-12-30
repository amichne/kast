package io.github.amichne.kast.symbol.intellij

import io.github.amichne.kast.symbol.contract.SymbolDiscoveryConstraints
import io.github.amichne.kast.symbol.contract.SymbolSearchScope
import io.github.amichne.kast.symbol.contract.SymbolSearchScopeRequest
import io.github.amichne.kast.workspace.intellij.read.IntellijReadObservation
import io.github.amichne.kast.workspace.intellij.read.IntellijSemanticSourceFileAdmission
import java.nio.file.Path
import java.util.concurrent.ConcurrentHashMap

/**
 * The search scopes of one bound host. Each scope admits only the source that the host admits.
 *
 * A compilation examines every source root of the workspace, and a query asks for its scope again for each declaration.
 * The model and the admission are the ones of one read authority, so an equal request gives an equal scope and is
 * compiled once. A rejection is not kept, because a rejected read does not continue.
 */
internal class BoundSearchScopes(
    private val fileAdmission: IntellijSemanticSourceFileAdmission,
    private val observation: IntellijReadObservation,
) {
    private val compiled = ConcurrentHashMap<BoundSearchScope, IntellijSearchScopeCompilation.Compiled>()

    fun query(scope: SymbolSearchScope, constraints: SymbolDiscoveryConstraints): IntellijSearchScopeQueryAdapter {
        val admits = { path: Path -> fileAdmission.admits(path, constraints.sourceSets, scope.generatedSources) }
        return IntellijSearchScopeQueryAdapter(
            compiler =
                IntellijSearchScopeCompiler(
                    constraints = constraints,
                    sourceRootAdmission = admits,
                    observation = observation,
                    fileAdmission = admits,
                ),
            compilations = { request, compile -> compiledOnce(BoundSearchScope(request, constraints), compile) },
        )
    }

    /** Reads that overlap can each compile the scope. No read waits in a read action for another one. */
    private fun compiledOnce(
        scope: BoundSearchScope,
        compile: () -> IntellijSearchScopeCompilation,
    ): IntellijSearchScopeCompilation =
        compiled[scope]
            ?: when (val compilation = compile()) {
                is IntellijSearchScopeCompilation.Compiled -> compiled.putIfAbsent(scope, compilation) ?: compilation
                is IntellijSearchScopeCompilation.Rejected -> compilation
            }
}

private data class BoundSearchScope(
    val request: SymbolSearchScopeRequest,
    val constraints: SymbolDiscoveryConstraints,
)
