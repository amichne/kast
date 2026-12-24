package io.github.amichne.kast.change.intellij

import com.intellij.openapi.application.ReadAction
import com.intellij.openapi.project.DumbService
import com.intellij.openapi.project.Project
import com.intellij.openapi.vfs.LocalFileSystem
import com.intellij.psi.PsiManager
import io.github.amichne.kast.change.verify.EditedSourceErrorObservation
import io.github.amichne.kast.change.verify.EditedSourceErrors
import io.github.amichne.kast.diagnostic.contract.DiagnosticCheckRequest
import io.github.amichne.kast.diagnostic.contract.DiagnosticCheckResult
import io.github.amichne.kast.diagnostic.contract.DiagnosticOperations
import io.github.amichne.kast.diagnostic.contract.DiagnosticScope
import io.github.amichne.kast.kernel.Refinement
import io.github.amichne.kast.symbol.contract.SymbolDiscoveryFileIdentity
import io.github.amichne.kast.workspace.intellij.read.hosted.HostedSemanticReadContext
import java.nio.file.Path
import org.jetbrains.kotlin.psi.KtFile

/** Explains a failed verification. The diagnostic check revalidates the authority that also covers the text read. */
internal object HostedEditedSourceErrors {
    suspend fun observe(
        project: Project,
        context: HostedSemanticReadContext,
        file: SymbolDiscoveryFileIdentity.Workspace,
        diagnostics: DiagnosticOperations,
    ): EditedSourceErrorObservation {
        val source =
            when (val read = read(project, file)) {
                is EditedSource.Read -> read
                EditedSource.Unavailable -> return EditedSourceErrorObservation.Unavailable
            }
        val scope =
            when (val admitted = DiagnosticScope.fromCanonicalPaths(context.authority, listOf(source.path))) {
                is Refinement.Refined -> admitted.value
                is Refinement.Rejected -> return EditedSourceErrorObservation.Unavailable
            }
        return when (val checked = diagnostics.check(DiagnosticCheckRequest(scope))) {
            is DiagnosticCheckResult.Complete -> EditedSourceErrors.observe(source.text, checked.batch.facts)
            is DiagnosticCheckResult.Qualified ->
                when (val partial = EditedSourceErrors.observe(source.text, checked.batch.facts)) {
                    is EditedSourceErrorObservation.Observed -> partial
                    EditedSourceErrorObservation.NoErrors,
                    EditedSourceErrorObservation.Unavailable -> EditedSourceErrorObservation.Unavailable
                }
            // A declaration in the missing source can be what the text lacks, so these errors explain nothing.
            is DiagnosticCheckResult.SourceRootsNotImported,
            is DiagnosticCheckResult.Rejected -> EditedSourceErrorObservation.Unavailable
        }
    }

    /** The project's local file system supplies the path, so this read selects no ambient file system. */
    private fun read(project: Project, file: SymbolDiscoveryFileIdentity.Workspace): EditedSource {
        if (project.isDisposed || DumbService.getInstance(project).isDumb) return EditedSource.Unavailable
        return ReadAction.nonBlocking<EditedSource> {
                val virtual = LocalFileSystem.getInstance().findFileByPath(file.path.value)
                val psi = virtual?.let { PsiManager.getInstance(project).findFile(it) }
                if (virtual != null && psi is KtFile) EditedSource.Read(virtual.toNioPath(), psi.text)
                else EditedSource.Unavailable
            }
            .inSmartMode(project)
            .executeSynchronously()
    }

    private sealed interface EditedSource {
        data class Read(val path: Path, val text: String) : EditedSource

        data object Unavailable : EditedSource
    }
}
