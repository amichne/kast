package io.github.amichne.kast.symbol.intellij

import com.intellij.openapi.project.Project
import io.github.amichne.kast.kernel.ReadLimits
import io.github.amichne.kast.symbol.contract.DeclarationFactsCompilerPort
import io.github.amichne.kast.symbol.contract.ExactSymbolRequest
import io.github.amichne.kast.symbol.contract.SourceRootCoverage
import io.github.amichne.kast.symbol.contract.SourceRootCoveragePort
import io.github.amichne.kast.symbol.contract.SymbolCompilation
import io.github.amichne.kast.symbol.contract.SymbolCompilerPort
import io.github.amichne.kast.symbol.contract.SymbolCompilerRejection
import io.github.amichne.kast.symbol.contract.SymbolDescriptionCompilation
import io.github.amichne.kast.symbol.contract.SymbolDiscoveryConstraints
import io.github.amichne.kast.symbol.contract.SymbolDiscoveryMatch
import io.github.amichne.kast.symbol.contract.SymbolDiscoveryRequest
import io.github.amichne.kast.symbol.contract.SymbolDiscoveryTarget
import io.github.amichne.kast.symbol.contract.SymbolExactCompilerPort
import io.github.amichne.kast.symbol.contract.SymbolExactCompilerRejection
import io.github.amichne.kast.symbol.contract.SymbolGeneratedSourcePolicy
import io.github.amichne.kast.symbol.contract.SymbolLibraryPolicy
import io.github.amichne.kast.symbol.contract.SymbolNameDiscoveryKind
import io.github.amichne.kast.symbol.contract.SymbolResolutionCompilation
import io.github.amichne.kast.symbol.contract.SymbolResolutionRequest
import io.github.amichne.kast.symbol.contract.SymbolSearchScope
import io.github.amichne.kast.symbol.contract.evidenceSources
import io.github.amichne.kast.workspace.contract.SemanticReadAuthority
import io.github.amichne.kast.workspace.contract.WorkspaceSearchScopeModel
import io.github.amichne.kast.workspace.contract.WorkspaceSearchScopeModelCompilation
import io.github.amichne.kast.workspace.intellij.read.IntellijReadObservation
import io.github.amichne.kast.workspace.intellij.read.IntellijSemanticSourceFileAdmission

/** One admitted project and authority; the owning host checks epoch freshness around each call. */
class ProjectBoundIntellijSymbolPorts
private constructor(
    val discovery: SymbolCompilerPort,
    val exact: SymbolExactCompilerPort,
    val facts: DeclarationFactsCompilerPort,
) {
    companion object {
        fun create(
            project: Project,
            authority: SemanticReadAuthority,
            model: WorkspaceSearchScopeModel,
            fileAdmission: IntellijSemanticSourceFileAdmission,
            sourceRoots: SourceRootCoveragePort,
            observation: IntellijReadObservation = IntellijReadObservation.None,
            limits: ReadLimits = ReadLimits.Default,
            capture: IntellijExactRevalidationCapture? = null,
        ): ProjectBoundIntellijSymbolPorts {
            val compiledModel = WorkspaceSearchScopeModelCompilation.Compiled(model)
            val unread = UnreadDeclarationSources(project, fileAdmission.unread())
            val scopes = BoundSearchScopes(fileAdmission, observation)
            val plugins = IntellijCompilerPluginCoverage(observation)
            return ProjectBoundIntellijSymbolPorts(
                SymbolCompilerPort { request ->
                    if (request.unsupportedByBoundHost()) {
                        SymbolCompilation.Rejected(SymbolCompilerRejection.SCOPE_REJECTED)
                    } else if (request.scope.lease != authority || project.isDisposed) {
                        SymbolCompilation.Rejected(SymbolCompilerRejection.WORKSPACE_INDEX_UNAVAILABLE)
                    } else {
                        // Discovery answers absence, so an owned root the IDE never imported must not hide source that
                        // was created after the import. An exact lookup reads one retained declaration instead; roots
                        // it never names cannot change its answer.
                        val imported =
                            when (val coverage = sourceRoots.cover(request.evidenceSources())) {
                                is SourceRootCoverage.Imported -> coverage.proof
                                is SourceRootCoverage.NotImported ->
                                    return@SymbolCompilerPort SymbolCompilation.SourceRootsNotImported(coverage.roots)
                            }
                        IntellijSymbolCompilerAdapter(
                                IntellijNativeDiscoveryAdapter(
                                    scopes.query(request.scope.scope, request.constraints),
                                    observation,
                                    limits,
                                )
                            )
                            .compile(project, request, compiledModel, imported)
                            .let { unread.qualify(request, it) }
                    }
                },
                object : SymbolExactCompilerPort {
                    private fun exact(scope: SymbolSearchScope, constraints: SymbolDiscoveryConstraints) =
                        IntellijSymbolExactCompilerAdapter(
                            IntellijSymbolSelectorResolver(
                                scopeQuery = scopes.query(scope, constraints),
                                observation = observation,
                                limits = limits,
                                capture = capture,
                            )
                        )

                    override suspend fun resolve(request: SymbolResolutionRequest): SymbolResolutionCompilation =
                        if (request.selection.scope.unsupportedByBoundHost(request.selection.constraints)) {
                            SymbolResolutionCompilation.Rejected(SymbolExactCompilerRejection.SCOPE_REJECTED)
                        } else
                            exact(request.selection.scope, request.selection.constraints)
                                .resolve(project, authority, request, compiledModel)

                    override suspend fun describe(request: ExactSymbolRequest): SymbolDescriptionCompilation =
                        if (request.selector.scope.unsupportedByBoundHost(request.selector.constraints)) {
                            SymbolDescriptionCompilation.Rejected(SymbolExactCompilerRejection.SCOPE_REJECTED)
                        } else
                            exact(request.selector.scope, request.selector.constraints)
                                .describe(project, authority, request, compiledModel)
                },
                BoundDeclarationFactsPort(
                    project = project,
                    authority = authority,
                    model = compiledModel,
                    sourceRoots = sourceRoots,
                    scopes = scopes,
                    reader = { scopeQuery ->
                        IntellijDeclarationFactsReader(
                            scopeQuery = scopeQuery,
                            plugins = plugins,
                            observation = observation,
                            limits = limits,
                        )
                    },
                ),
            )
        }
    }
}

/**
 * Dependency names are unbounded, so a library search needs one exact name in one package family, or the class or
 * package that declares the function.
 */
private fun SymbolDiscoveryRequest.unsupportedByBoundHost(): Boolean {
    if (scope.scope.unsupportedByBoundHost(constraints)) return true
    if (!scope.scope.includesLibraries()) return false
    return when (val selected = target) {
        is SymbolDiscoveryTarget.LibraryFunction -> false
        is SymbolDiscoveryTarget.Name ->
            selected.match != SymbolDiscoveryMatch.EXACT_NAME || selected.kind == SymbolNameDiscoveryKind.FILE
        is SymbolDiscoveryTarget.All,
        is SymbolDiscoveryTarget.TextDeclarations,
        is SymbolDiscoveryTarget.Location,
        is SymbolDiscoveryTarget.Text -> true
    }
}

internal fun SymbolSearchScope.unsupportedByBoundHost(constraints: SymbolDiscoveryConstraints): Boolean =
    generatedSources == SymbolGeneratedSourcePolicy.INCLUDE || includesLibraries() && constraints.packageName == null

private fun SymbolSearchScope.includesLibraries(): Boolean =
    this is SymbolSearchScope.Workspace && libraries == SymbolLibraryPolicy.INCLUDE
