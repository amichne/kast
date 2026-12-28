package io.github.amichne.kast.symbol.intellij

import com.intellij.openapi.project.Project
import io.github.amichne.kast.kernel.Refinement
import io.github.amichne.kast.symbol.contract.DeclarationClassNamesCompilation
import io.github.amichne.kast.symbol.contract.DeclarationClassNamesRequest
import io.github.amichne.kast.symbol.contract.DeclarationFactsCompilation
import io.github.amichne.kast.symbol.contract.DeclarationFactsCompilerPort
import io.github.amichne.kast.symbol.contract.ExactSymbolRequest
import io.github.amichne.kast.symbol.contract.SourceRootCoverage
import io.github.amichne.kast.symbol.contract.SourceRootCoveragePort
import io.github.amichne.kast.symbol.contract.SymbolExactCompilerRejection
import io.github.amichne.kast.symbol.contract.evidenceSources
import io.github.amichne.kast.workspace.contract.SemanticReadAuthority
import io.github.amichne.kast.workspace.contract.WorkspaceSearchScopeModelCompilation

/** The facts reads of one bound authority. */
internal class BoundDeclarationFactsPort(
    private val project: Project,
    private val authority: SemanticReadAuthority,
    private val model: WorkspaceSearchScopeModelCompilation,
    private val sourceRoots: SourceRootCoveragePort,
    private val scopes: BoundSearchScopes,
    private val reader: (IntellijSearchScopeQueryAdapter) -> IntellijDeclarationFactsReader,
) : DeclarationFactsCompilerPort {
    override suspend fun read(request: ExactSymbolRequest): DeclarationFactsCompilation {
        val selector = request.selector
        if (selector.scope.unsupportedByBoundHost(selector.constraints))
            return DeclarationFactsCompilation.Rejected(SymbolExactCompilerRejection.SCOPE_REJECTED)
        val reader = reader(scopes.query(selector.scope, selector.constraints))
        return when (
            val facts =
                reader.read(project = project, currentLease = authority, request = request, modelCompilation = model)
        ) {
            is Refinement.Refined -> DeclarationFactsCompilation.Read(facts.value)
            is Refinement.Rejected -> DeclarationFactsCompilation.Rejected(facts.failure.toCompilerRejection())
        }
    }

    override suspend fun classify(request: DeclarationClassNamesRequest): DeclarationClassNamesCompilation =
        when (val names = reader(IntellijSearchScopeQueryAdapter()).classify(project, authority, request)) {
            is Refinement.Refined ->
                if (names.value.keys == request.names) DeclarationClassNamesCompilation.Classified(names.value)
                else absence(request)
            is Refinement.Rejected -> DeclarationClassNamesCompilation.Rejected(names.failure.toCompilerRejection())
        }

    /** An unknown name is absent only when the indexes cover every owned root; a class can wait in a new one. */
    private suspend fun absence(request: DeclarationClassNamesRequest): DeclarationClassNamesCompilation =
        when (val coverage = sourceRoots.cover(request.evidenceSources())) {
            is SourceRootCoverage.Imported -> DeclarationClassNamesCompilation.Absent(coverage.proof)
            is SourceRootCoverage.NotImported -> DeclarationClassNamesCompilation.SourceRootsNotImported(coverage.roots)
        }
}
