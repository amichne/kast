package io.github.amichne.kast.relation.intellij

import com.intellij.openapi.application.readAction
import com.intellij.openapi.editor.Document
import com.intellij.openapi.progress.ProcessCanceledException
import com.intellij.openapi.project.DumbService
import com.intellij.openapi.project.Project
import com.intellij.openapi.vfs.LocalFileSystem
import com.intellij.openapi.vfs.VirtualFile
import com.intellij.openapi.vfs.VirtualFileManager
import com.intellij.psi.PsiDocumentManager
import com.intellij.psi.PsiManager
import io.github.amichne.kast.kernel.ReadLimits
import io.github.amichne.kast.kernel.Refinement
import io.github.amichne.kast.relation.contract.ValueSitePlacement
import io.github.amichne.kast.relation.contract.ValueSitePlacementFailure
import io.github.amichne.kast.relation.contract.ValueSitePlacementRead
import io.github.amichne.kast.relation.contract.ValueSitePlacementRequest
import io.github.amichne.kast.relation.contract.ValueSourcePosition
import io.github.amichne.kast.symbol.contract.ExactDeclarationTextRange
import io.github.amichne.kast.symbol.contract.SymbolDiscoveryFileIdentity
import io.github.amichne.kast.workspace.contract.LiveSemanticReadAuthority
import io.github.amichne.kast.workspace.contract.SemanticReadAuthority
import io.github.amichne.kast.workspace.contract.SemanticReadLease
import io.github.amichne.kast.workspace.intellij.read.IntellijReadCall
import io.github.amichne.kast.workspace.intellij.read.IntellijReadObservation
import io.github.amichne.kast.workspace.intellij.read.IntellijReadStage
import io.github.amichne.kast.workspace.intellij.read.IntellijReadUnexpectedFailure
import io.github.amichne.kast.workspace.intellij.read.call
import java.nio.file.Path
import kotlinx.coroutines.CancellationException

/**
 * Reads the line and column of each requested range from the committed document that the PSI offsets index, under the
 * read authority that produced the ranges. The column counts UTF-16 code units, as the offsets do.
 */
internal class IntellijValueSitePlacementNative(
    private val observation: IntellijReadObservation,
    private val limits: ReadLimits,
) {
    @Suppress("TooGenericExceptionCaught")
    suspend fun place(
        project: Project,
        current: SemanticReadAuthority,
        request: ValueSitePlacementRequest,
    ): ValueSitePlacementRead {
        if (current != request.lease || !current.isCurrentPlacementAuthority())
            return ValueSitePlacementRead.Unplaced(ValueSitePlacementFailure.AUTHORITY_MOVED)
        return try {
            if (project.isDisposed || DumbService.isDumb(project))
                return ValueSitePlacementRead.Unplaced(ValueSitePlacementFailure.HOST_UNAVAILABLE)
            val read = readAction { placeCommitted(project, request) }
            if (current.isCurrentPlacementAuthority()) read
            else ValueSitePlacementRead.Unplaced(ValueSitePlacementFailure.AUTHORITY_MOVED)
        } catch (cancelled: ProcessCanceledException) {
            throw cancelled
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (failure: RuntimeException) {
            unexpected(failure)
        } catch (failure: LinkageError) {
            unexpected(failure)
        }
    }

    private fun placeCommitted(project: Project, request: ValueSitePlacementRequest): ValueSitePlacementRead {
        val file =
            virtualFile(request.file)
                ?: return ValueSitePlacementRead.Unplaced(ValueSitePlacementFailure.DOCUMENT_UNAVAILABLE)
        val psi =
            PsiManager.getInstance(project).findFile(file)
                ?: return ValueSitePlacementRead.Unplaced(ValueSitePlacementFailure.DOCUMENT_UNAVAILABLE)
        val document =
            PsiDocumentManager.getInstance(project).getLastCommittedDocument(psi)
                ?: return ValueSitePlacementRead.Unplaced(ValueSitePlacementFailure.DOCUMENT_UNAVAILABLE)
        val placements = LinkedHashMap<ExactDeclarationTextRange, ValueSitePlacement>()
        for (range in request.ranges) {
            if (range.endExclusive > document.textLength)
                return ValueSitePlacementRead.Unplaced(ValueSitePlacementFailure.RANGE_OUTSIDE_DOCUMENT)
            placements[range] =
                ValueSitePlacement(document.position(range.startInclusive), document.position(range.endExclusive))
        }
        return ValueSitePlacementRead.Placed.of(request, placements)
    }

    private fun virtualFile(identity: SymbolDiscoveryFileIdentity): VirtualFile? =
        when (identity) {
            is SymbolDiscoveryFileIdentity.Workspace ->
                observation.call(IntellijReadCall.VFS_FIND_FILE) {
                    LocalFileSystem.getInstance().findFileByNioFile(Path.of(identity.path.value))
                }
            is SymbolDiscoveryFileIdentity.External ->
                observation.call(IntellijReadCall.VFS_FIND_FILE) {
                    VirtualFileManager.getInstance().findFileByUrl(identity.url.value)
                }
        }

    private fun unexpected(failure: Throwable): ValueSitePlacementRead {
        observation.unexpected(IntellijReadUnexpectedFailure.capture(IntellijReadStage.VALUE_FLOW, failure, limits))
        return ValueSitePlacementRead.Unplaced(ValueSitePlacementFailure.UNEXPECTED_FAILURE)
    }
}

/** A document offset at most its length; the line and column count from 1. */
private fun Document.position(offset: Int): ValueSourcePosition {
    val line = getLineNumber(offset)
    return when (val position = ValueSourcePosition.of(line + 1, offset - getLineStartOffset(line) + 1)) {
        is Refinement.Refined -> position.value
        is Refinement.Rejected -> error("A document line and column count from 1")
    }
}

private fun SemanticReadAuthority.isCurrentPlacementAuthority(): Boolean =
    when (this) {
        is LiveSemanticReadAuthority -> withCurrentOwner { Unit } is Refinement.Refined
        is SemanticReadLease -> true
    }
