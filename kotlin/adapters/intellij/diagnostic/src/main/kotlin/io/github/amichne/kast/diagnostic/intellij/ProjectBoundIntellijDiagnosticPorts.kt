package io.github.amichne.kast.diagnostic.intellij

import com.intellij.openapi.project.Project
import io.github.amichne.kast.diagnostic.contract.DiagnosticCompilation
import io.github.amichne.kast.diagnostic.contract.DiagnosticCompilerPort
import io.github.amichne.kast.diagnostic.contract.DiagnosticCompilerRejection
import io.github.amichne.kast.kernel.ReadLimits
import io.github.amichne.kast.symbol.contract.SymbolDiscoverySourceSets
import io.github.amichne.kast.symbol.contract.SymbolGeneratedSourcePolicy
import io.github.amichne.kast.workspace.contract.SemanticReadAuthority
import io.github.amichne.kast.workspace.contract.WorkspaceSearchScopeModel
import io.github.amichne.kast.workspace.intellij.read.IntellijReadObservation
import io.github.amichne.kast.workspace.intellij.read.IntellijSemanticSourceFileAdmission
import java.nio.file.Path

/** Diagnostic enumeration and K2 reads in the admitted project, with no workspace lookup. */
class ProjectBoundIntellijDiagnosticPorts
private constructor(
    val compiler: DiagnosticCompilerPort,
    val enumeration: io.github.amichne.kast.diagnostic.contract.DiagnosticScopeEnumerator,
) {
    companion object {
        fun create(
            project: Project,
            authority: SemanticReadAuthority,
            model: WorkspaceSearchScopeModel,
            fileAdmission: IntellijSemanticSourceFileAdmission,
            limits: ReadLimits = ReadLimits.Default,
            observation: IntellijReadObservation = IntellijReadObservation.None,
        ): ProjectBoundIntellijDiagnosticPorts {
            fun admits(path: Path): Boolean =
                model.workspaceRoot == authority.workspaceRoot &&
                    model.sourceRoots.any { path.startsWith(Path.of(it.sourceRoot.value)) } &&
                    // Diagnostics report on authored sources only; generated output is not a change target.
                    fileAdmission.admits(path, SymbolDiscoverySourceSets.All, SymbolGeneratedSourcePolicy.EXCLUDE)
            val adapter =
                IntellijDiagnosticCompilerAdapter(
                    IntellijDiagnosticCompilerQuery(limits, ::admits, observation),
                    LoggingIntellijDiagnosticCompilationObserver,
                )
            return ProjectBoundIntellijDiagnosticPorts(
                enumeration =
                    projectBoundDiagnosticEnumeration(
                        project = project,
                        authority = authority,
                        limits = limits,
                        admitsFile = ::admits,
                        observation = observation,
                    ),
                compiler =
                    DiagnosticCompilerPort { scope ->
                        if (model.workspaceRoot != authority.workspaceRoot) {
                            DiagnosticCompilation.Rejected(DiagnosticCompilerRejection.WORKSPACE_ROOT_MISMATCH)
                        } else adapter.read(project, authority, scope)
                    },
            )
        }
    }
}
