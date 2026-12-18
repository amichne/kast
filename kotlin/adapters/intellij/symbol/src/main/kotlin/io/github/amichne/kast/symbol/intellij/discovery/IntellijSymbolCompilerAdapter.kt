package io.github.amichne.kast.symbol.intellij

import com.intellij.openapi.project.Project
import io.github.amichne.kast.symbol.contract.SymbolCompilation
import io.github.amichne.kast.symbol.contract.SymbolCompilerRejection
import io.github.amichne.kast.symbol.contract.SymbolDiscoveryRequest
import io.github.amichne.kast.workspace.contract.WorkspaceSearchScopeModelCompilation

/** Public native boundary that compiles scope before bounded IntelliJ index discovery. */
class IntellijSymbolCompilerAdapter internal constructor(private val nativeDiscovery: IntellijNativeDiscoveryAdapter) {
    constructor() : this(IntellijNativeDiscoveryAdapter())

    /**
     * Proof transition: `(Project, SymbolDiscoveryRequest, WorkspaceSearchScopeModelCompilation) -> SymbolCompilation`.
     *
     * A compiled result establishes request-local scope compilation before bounded index access and detached
     * authority-bound candidate projection. [SymbolCompilerRejection] is the closed expected failure. The live
     * [Project], compiled scope, provider, VFS, and PSI values remain inside this call.
     */
    suspend fun compile(
        project: Project,
        request: SymbolDiscoveryRequest,
        modelCompilation: WorkspaceSearchScopeModelCompilation,
    ): SymbolCompilation =
        when (val result = nativeDiscovery.discover(project, request, modelCompilation)) {
            is IntellijNativeDiscoveryResult.Discovered -> SymbolCompilation.Compiled(result.outcome)
            is IntellijNativeDiscoveryResult.ScopeRejected ->
                result.failures
                    .filterIsInstance<IntellijSearchScopeFailure.SourceRootNotImported>()
                    .firstOrNull()
                    ?.let {
                        SymbolCompilation.SourceRootsNotImported(it.roots)
                    }
                    ?: SymbolCompilation.Rejected(
                        when {
                            IntellijSearchScopeFailure.SourceSetsNotInModel in result.failures ->
                                SymbolCompilerRejection.SCOPE_SOURCE_SET_NOT_IN_MODEL
                            IntellijSearchScopeFailure.DirectoryAbsent in result.failures ->
                                SymbolCompilerRejection.SCOPE_DIRECTORY_ABSENT
                            IntellijSearchScopeFailure.DirectoryOutsideSourceRoots in result.failures ->
                                SymbolCompilerRejection.SCOPE_DIRECTORY_OUTSIDE_SOURCE_ROOTS
                            IntellijSearchScopeFailure.DirectoryInExcludedSourceRoots in result.failures ->
                                SymbolCompilerRejection.SCOPE_DIRECTORY_IN_EXCLUDED_SOURCE_ROOTS
                            else -> SymbolCompilerRejection.SCOPE_REJECTED
                        }
                    )
            is IntellijNativeDiscoveryResult.Rejected ->
                SymbolCompilation.Rejected(
                    when (result.reason) {
                        IntellijNativeDiscoveryRejection.DUMB_MODE,
                        IntellijNativeDiscoveryRejection.PROJECT_DISPOSED ->
                            SymbolCompilerRejection.WORKSPACE_INDEX_UNAVAILABLE
                        IntellijNativeDiscoveryRejection.NO_NATIVE_PROVIDERS ->
                            SymbolCompilerRejection.PROVIDER_UNAVAILABLE
                        IntellijNativeDiscoveryRejection.NAME_COMPILER_GENERATED ->
                            SymbolCompilerRejection.NAME_COMPILER_GENERATED
                        IntellijNativeDiscoveryRejection.INTERNAL_INVARIANT ->
                            SymbolCompilerRejection.INTERNAL_INVARIANT
                    }
                )
        }
}
