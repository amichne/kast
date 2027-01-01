package io.github.amichne.kast.runtime.hosted.lifecycle

import com.intellij.openapi.diagnostic.Logger
import com.intellij.openapi.project.Project
import io.github.amichne.kast.distribution.contract.gradle.ManagedImportReuse
import io.github.amichne.kast.kernel.Refinement
import io.github.amichne.kast.symbol.intellij.IntellijUnimportedSourceRoots
import io.github.amichne.kast.workspace.contract.CanonicalWorkspaceRoot
import io.github.amichne.kast.workspace.contract.ModelOwnedSourceRoot
import io.github.amichne.kast.workspace.intellij.read.ImportedSourceRootAdmission
import io.github.amichne.kast.workspace.intellij.read.NamedGradleSourceScopeFailure
import io.github.amichne.kast.workspace.intellij.read.readHostedConfiguration
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.job
import kotlinx.coroutines.withContext

/**
 * A saved model is current only if every owned root that holds source is one the IDE model contains. The probe walks
 * the disk off the read lock, by the rule and budget that a discovery scope applies, so a reused model never meets a
 * query with the rejection that only an import clears.
 */
internal suspend fun sourceRootReuse(project: Project, root: CanonicalWorkspaceRoot): ManagedImportReuse {
    val log = Logger.getInstance(IdeLifecycleNative::class.java)
    val limits =
        when (val configuration = readHostedConfiguration()) {
            is Refinement.Refined -> configuration.value
            is Refinement.Rejected -> {
                log.info("kast_managed_import_source_roots configuration_failure=${configuration.failure}")
                return ManagedImportReuse.SOURCE_ROOTS_UNOBSERVED
            }
        }
    val job = currentCoroutineContext().job
    val observed =
        when (val captured = ImportedSourceRootAdmission.capture(project, root, limits)) {
            is Refinement.Rejected -> Refinement.Rejected(captured.failure)
            is Refinement.Refined ->
                withContext(Dispatchers.IO) {
                    val admission = captured.value
                    Refinement.Refined(
                        IntellijUnimportedSourceRoots.holdingSource(
                            admission.workspaceRoot,
                            admission.unadmitted,
                            admission.owners,
                            admission::excludes,
                            cancellation = { job.ensureActive() },
                        )
                    )
                }
        }
    when (observed) {
        is Refinement.Rejected -> log.info("kast_managed_import_source_roots failure=${observed.failure}")
        is Refinement.Refined ->
            if (observed.value.isNotEmpty())
                log.info(
                    "kast_managed_import_source_roots unimported=${observed.value.size} first=" +
                        observed.value.take(LOGGED_ROOTS).map { it.sourceRoot.value }
                )
    }
    return sourceRootReuse(observed)
}

private const val LOGGED_ROOTS = 8

/** The reuse decision for the observed unimported roots that hold source. */
internal fun sourceRootReuse(
    observed: Refinement<List<ModelOwnedSourceRoot>, NamedGradleSourceScopeFailure>
): ManagedImportReuse =
    when (observed) {
        is Refinement.Rejected -> ManagedImportReuse.SOURCE_ROOTS_UNOBSERVED
        is Refinement.Refined ->
            if (observed.value.isEmpty()) ManagedImportReuse.CURRENT else ManagedImportReuse.SOURCE_ROOT_UNIMPORTED
    }
