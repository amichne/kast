package io.github.amichne.kast.symbol.intellij

import com.intellij.openapi.project.Project
import com.intellij.openapi.vfs.VirtualFile
import com.intellij.psi.search.GlobalSearchScope
import io.github.amichne.kast.symbol.contract.SymbolSearchScopeRequest
import io.github.amichne.kast.workspace.contract.WorkspaceSearchScopeModelCompilation

internal sealed interface IntellijScopedQueryResult<out Value> {
    data class Completed<Value>(val value: Value) : IntellijScopedQueryResult<Value>

    data class Rejected(val failures: Set<IntellijSearchScopeFailure>) : IntellijScopedQueryResult<Nothing>
}

/** Gives the compilation of a request: the result of `compile`, or an equal one that the owner of the scopes kept. */
internal fun interface IntellijSearchScopeCompilations {
    fun of(
        request: SymbolSearchScopeRequest,
        compile: () -> IntellijSearchScopeCompilation,
    ): IntellijSearchScopeCompilation
}

internal class IntellijSearchScopeQueryAdapter(
    private val compiler: IntellijSearchScopeCompiler = IntellijSearchScopeCompiler(),
    private val compilations: IntellijSearchScopeCompilations = IntellijSearchScopeCompilations { _, compile ->
        compile()
    },
) {
    /**
     * Compiles the detached policy before invoking [query]. Rejected ownership never enters native PSI or index work,
     * and the callback receives only the proof-carrying compiled capability.
     */
    fun <Value> execute(
        project: Project,
        request: SymbolSearchScopeRequest,
        modelCompilation: WorkspaceSearchScopeModelCompilation,
        query: (CompiledIntellijSearchScope) -> Value,
    ): IntellijScopedQueryResult<Value> =
        executeCompilation(
            compilation = compilations.of(request) { compiler.compile(project, request, modelCompilation) },
            query = query,
        )

    internal fun <Value> execute(
        request: SymbolSearchScopeRequest,
        modelCompilation: WorkspaceSearchScopeModelCompilation,
        baseScope: GlobalSearchScope,
        nativePath: (VirtualFile) -> IntellijVirtualFilePath,
        libraryMembership: (VirtualFile) -> IntellijLibraryMembership,
        query: (CompiledIntellijSearchScope) -> Value,
    ): IntellijScopedQueryResult<Value> =
        executeCompilation(
            compilation =
                compilations.of(request) {
                    compiler.compile(
                        request,
                        modelCompilation,
                        baseScope,
                        nativePath,
                        libraryMembership,
                    )
                },
            query = query,
        )

    private fun <Value> executeCompilation(
        compilation: IntellijSearchScopeCompilation,
        query: (CompiledIntellijSearchScope) -> Value,
    ): IntellijScopedQueryResult<Value> =
        when (compilation) {
            is IntellijSearchScopeCompilation.Compiled ->
                IntellijScopedQueryResult.Completed(query(compilation.capability))
            is IntellijSearchScopeCompilation.Rejected -> IntellijScopedQueryResult.Rejected(compilation.failures)
        }
}
