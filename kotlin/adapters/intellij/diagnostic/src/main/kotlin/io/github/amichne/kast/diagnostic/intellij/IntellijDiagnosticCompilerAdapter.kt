package io.github.amichne.kast.diagnostic.intellij

import com.intellij.openapi.application.readAction
import com.intellij.openapi.progress.ProcessCanceledException
import com.intellij.openapi.project.DumbService
import com.intellij.openapi.project.Project
import com.intellij.openapi.vfs.LocalFileSystem
import com.intellij.psi.PsiManager
import io.github.amichne.kast.diagnostic.contract.DiagnosticCompilation
import io.github.amichne.kast.diagnostic.contract.DiagnosticCompilerRejection
import io.github.amichne.kast.diagnostic.contract.DiagnosticLimitationReason
import io.github.amichne.kast.diagnostic.contract.DiagnosticScope
import io.github.amichne.kast.diagnostic.contract.DiagnosticSourceFile
import io.github.amichne.kast.kernel.ReadLimits
import io.github.amichne.kast.workspace.contract.SemanticReadAuthority
import io.github.amichne.kast.workspace.intellij.read.IntellijModuleIdentity
import io.github.amichne.kast.workspace.intellij.read.IntellijModuleJdkBindings
import io.github.amichne.kast.workspace.intellij.read.IntellijProjectFileClassification
import io.github.amichne.kast.workspace.intellij.read.IntellijProjectFileIndexClassifier
import io.github.amichne.kast.workspace.intellij.read.IntellijReadObservation
import io.github.amichne.kast.workspace.intellij.read.IntellijReadPhase
import io.github.amichne.kast.workspace.intellij.read.ModuleJdkBinding
import io.github.amichne.kast.workspace.intellij.read.ModuleJdkFailure
import io.github.amichne.kast.workspace.intellij.read.ModuleJdkLookup
import io.github.amichne.kast.workspace.intellij.read.ModuleJdkStage
import java.nio.file.Path
import kotlinx.coroutines.CancellationException
import org.jetbrains.kotlin.analysis.api.analyze
import org.jetbrains.kotlin.analysis.api.components.KaDiagnosticCheckerFilter
import org.jetbrains.kotlin.psi.KtFile

internal sealed interface IntellijDiagnosticLeaseAdmission {
    data object Admitted : IntellijDiagnosticLeaseAdmission

    data class Rejected(val reason: DiagnosticCompilerRejection) : IntellijDiagnosticLeaseAdmission
}

/**
 * Proof transition: `(SemanticReadAuthority, SemanticReadAuthority) -> IntellijDiagnosticLeaseAdmission`.
 *
 * Admitted proves exact canonical root and authority equality. Rejected preserves root mismatch or authority movement
 * as [DiagnosticCompilerRejection]. Raw identity extraction stays at the workspace publication boundary.
 */
internal fun admitDiagnosticLease(
    current: SemanticReadAuthority,
    requested: SemanticReadAuthority,
): IntellijDiagnosticLeaseAdmission =
    when {
        current.workspaceRoot != requested.workspaceRoot ->
            IntellijDiagnosticLeaseAdmission.Rejected(DiagnosticCompilerRejection.WORKSPACE_ROOT_MISMATCH)
        current != requested -> IntellijDiagnosticLeaseAdmission.Rejected(DiagnosticCompilerRejection.GENERATION_MOVED)
        else -> IntellijDiagnosticLeaseAdmission.Admitted
    }

internal class IntellijDiagnosticCompilerQuery(
    private val limits: ReadLimits,
    private val fileAdmission: (Path) -> Boolean = { true },
    private val observation: IntellijReadObservation = IntellijReadObservation.None,
) {
    /**
     * Proof transition: `(Project, SemanticReadAuthority, DiagnosticScope) -> DiagnosticCompilation`.
     *
     * A non-rejected result establishes current lease equality, exact-file VFS and source-content admission,
     * request-local K2 analysis, detached facts, and complete or qualified per-file coverage.
     * [DiagnosticCompilerRejection] is the closed expected failure. Live Project, VFS, PSI, read-action, and K2 values
     * remain within this call; cancellation propagates.
     */
    suspend fun read(
        project: Project,
        currentLease: SemanticReadAuthority,
        scope: DiagnosticScope,
    ): DiagnosticCompilation {
        when (val admission = admitDiagnosticLease(currentLease, scope.lease)) {
            IntellijDiagnosticLeaseAdmission.Admitted -> Unit
            is IntellijDiagnosticLeaseAdmission.Rejected -> return DiagnosticCompilation.Rejected(admission.reason)
        }
        if (project.isDisposed) {
            return DiagnosticCompilation.Rejected(DiagnosticCompilerRejection.WORKSPACE_INDEX_UNAVAILABLE)
        }
        return guardedDiagnosticCompilation(observation) {
            readAction {
                diagnosticCompilationAttempt(scope) { collector ->
                    if (DumbService.isDumb(project)) {
                        scope.files.forEach { file ->
                            val _ = collector.recordLimitation(file, DiagnosticLimitationReason.INDEXING)
                        }
                    } else {
                        val jdks = mutableMapOf<IntellijModuleIdentity, ModuleJdkLookup>()
                        scope.files.forEach { file -> collectFile(project, scope, file, collector, jdks) }
                        val bindings = jdks.values.filterIsInstance<ModuleJdkLookup.Observed>().map { it.binding }
                        if (bindings.isNotEmpty())
                            IntellijModuleJdkBindings.log(ModuleJdkStage.DIAGNOSTIC_CHECK, bindings)
                    }
                }
            }
        }
    }

    private fun collectFile(
        project: Project,
        scope: DiagnosticScope,
        file: DiagnosticSourceFile,
        collector: IntellijDiagnosticCollector,
        jdks: MutableMap<IntellijModuleIdentity, ModuleJdkLookup>,
    ) {
        observation.phase(IntellijReadPhase.DIAGNOSTIC_SCOPE)
        val virtualFile = LocalFileSystem.getInstance().findFileByPath(file.value)
        if (virtualFile == null || !virtualFile.isValid || virtualFile.isDirectory) {
            val _ = collector.recordLimitation(file, DiagnosticLimitationReason.FILE_UNAVAILABLE)
            return
        }
        if (!fileAdmission(Path.of(file.value))) {
            val _ = collector.recordLimitation(file, DiagnosticLimitationReason.OUTSIDE_SOURCE_CONTENT)
            return
        }
        val owner =
            when (val classified = IntellijProjectFileIndexClassifier.classify(project, virtualFile, limits)) {
                is IntellijProjectFileClassification.Source -> classified.module
                is IntellijProjectFileClassification.NotSource -> {
                    val _ = collector.recordLimitation(file, DiagnosticLimitationReason.OUTSIDE_SOURCE_CONTENT)
                    return
                }
                is IntellijProjectFileClassification.Library -> {
                    val _ = collector.recordLimitation(file, DiagnosticLimitationReason.OUTSIDE_SOURCE_CONTENT)
                    return
                }
                is IntellijProjectFileClassification.Rejected -> {
                    val _ = collector.recordLimitation(file, DiagnosticLimitationReason.ANALYSIS_UNAVAILABLE)
                    return
                }
            }
        // Without a resolved JDK the compiler reports the broken model, not the source; never present that as findings.
        val binding =
            when (val lookup = jdks.getOrPut(owner) { IntellijModuleJdkBindings.observe(project, owner) }) {
                is ModuleJdkLookup.Observed -> lookup.binding
                ModuleJdkLookup.ModuleUnavailable -> {
                    val _ = collector.recordLimitation(file, DiagnosticLimitationReason.ANALYSIS_UNAVAILABLE)
                    return
                }
            }
        when (binding) {
            is ModuleJdkBinding.Resolved,
            is ModuleJdkBinding.NotRequired -> Unit
            is ModuleJdkBinding.Unresolved -> {
                val _ = collector.recordLimitation(file, binding.failure.limitationReason())
                return
            }
        }
        val psiFile = PsiManager.getInstance(project).findFile(virtualFile)
        if (psiFile == null) {
            val _ = collector.recordLimitation(file, DiagnosticLimitationReason.PSI_UNAVAILABLE)
            return
        }
        val kotlinFile = psiFile as? KtFile
        if (kotlinFile == null) {
            val _ = collector.recordLimitation(file, DiagnosticLimitationReason.UNSUPPORTED_FILE_KIND)
            return
        }
        collectDiagnosticAnalysis(file, collector, observation) {
            analyze(kotlinFile) {
                kotlinFile.collectDiagnostics(KaDiagnosticCheckerFilter.EXTENDED_AND_COMMON_CHECKERS).map { diagnostic
                    ->
                    projectDiagnostic(scope, file, diagnostic)
                }
            }
        }
    }
}

/** Public native K2 boundary for exact-scope authority-bound diagnostic compilation. */
class IntellijDiagnosticCompilerAdapter
internal constructor(
    private val query: IntellijDiagnosticCompilerQuery,
    private val observer: IntellijDiagnosticCompilationObserver,
) {
    constructor() :
        this(IntellijDiagnosticCompilerQuery(ReadLimits.Default), LoggingIntellijDiagnosticCompilationObserver)

    /**
     * Proof transition: `(Project, SemanticReadAuthority, DiagnosticScope) -> DiagnosticCompilation`.
     *
     * Complete or qualified output carries only detached exact-scope diagnostics and coverage for the requested
     * authority. [DiagnosticCompilerRejection] is the closed expected failure. Project, VFS, PSI, read-action, and K2
     * values never cross this boundary.
     */
    suspend fun read(
        project: Project,
        currentLease: SemanticReadAuthority,
        scope: DiagnosticScope,
    ): DiagnosticCompilation =
        try {
            query.read(project, currentLease, scope).also { result -> observer.observe(result.observation()) }
        } catch (cancelled: ProcessCanceledException) {
            observer.observe(IntellijDiagnosticCompilationEvidence.Cancelled)
            throw cancelled
        } catch (cancelled: CancellationException) {
            observer.observe(IntellijDiagnosticCompilationEvidence.Cancelled)
            throw cancelled
        }
}

/** Each missing-JDK cause keeps its own limitation, so the reported qualification names it. */
internal fun ModuleJdkFailure.limitationReason(): DiagnosticLimitationReason =
    when (this) {
        ModuleJdkFailure.Undeclared -> DiagnosticLimitationReason.MODULE_JDK_UNDECLARED
        is ModuleJdkFailure.Unregistered -> DiagnosticLimitationReason.MODULE_JDK_UNREGISTERED
        is ModuleJdkFailure.NotJava -> DiagnosticLimitationReason.MODULE_JDK_NOT_JAVA
        is ModuleJdkFailure.WithoutClasses -> DiagnosticLimitationReason.MODULE_JDK_WITHOUT_CLASSES
    }
