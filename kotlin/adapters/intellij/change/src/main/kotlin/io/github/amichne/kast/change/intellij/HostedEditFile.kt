package io.github.amichne.kast.change.intellij

import com.intellij.openapi.application.ReadAction
import com.intellij.openapi.command.WriteCommandAction
import com.intellij.openapi.diagnostic.Logger
import com.intellij.openapi.editor.Document
import com.intellij.openapi.fileEditor.FileDocumentManager
import com.intellij.openapi.fileEditor.impl.LoadTextUtil
import com.intellij.openapi.project.Project
import com.intellij.openapi.vfs.LocalFileSystem
import com.intellij.openapi.vfs.VfsUtil
import com.intellij.openapi.vfs.VirtualFile
import com.intellij.psi.PsiDocumentManager
import io.github.amichne.kast.change.apply.SourceWriteAccess
import io.github.amichne.kast.change.recovery.AddDeclarationRollbackFailure
import io.github.amichne.kast.change.recovery.AddDeclarationRollbackResult
import io.github.amichne.kast.change.recovery.EditFileObservation
import io.github.amichne.kast.change.recovery.EditFilePort
import io.github.amichne.kast.change.recovery.EditFileUnavailability
import io.github.amichne.kast.kernel.ReadLimits
import io.github.amichne.kast.kernel.Refinement
import io.github.amichne.kast.workspace.intellij.read.hosted.HostedPreWriteObservation
import java.nio.file.Files
import java.nio.file.LinkOption.NOFOLLOW_LINKS
import java.nio.file.Path

/**
 * The file of a started edit, as bytes. An interrupted save can leave a part of a text, or none, so unlike
 * [IntellijExistingSourceRollback] this never asks for a Kotlin file or for one of the two known texts.
 */
internal class HostedEditFile(
    private val project: Project,
    private val path: Path,
    private val guard: HostedPreWriteObservation,
    private val limits: ReadLimits,
) : EditFilePort {
    override fun observe(): EditFileObservation =
        try {
            when {
                Files.notExists(path, NOFOLLOW_LINKS) -> EditFileObservation.Missing
                !ideFollowsFile() -> EditFileObservation.Unavailable(EditFileUnavailability.UNSAVED)
                else -> readContent()
            }
        } catch (_: java.io.IOException) {
            EditFileObservation.Unavailable(EditFileUnavailability.UNREADABLE)
        }

    private fun readContent(): EditFileObservation =
        when (val read = Files.newInputStream(path).use { readBoundedMutationSource(it, limits) }) {
            is BoundedMutationSourceRead.Complete ->
                EditFileObservation.Content(
                    read.bytes,
                    if (Files.isWritable(path)) SourceWriteAccess.Writable else SourceWriteAccess.ReadOnly,
                )
            BoundedMutationSourceRead.LimitExceeded -> EditFileObservation.Unavailable(EditFileUnavailability.TOO_LARGE)
        }

    /** A refresh over unsaved text makes the IDE ask the user which text wins, so that text comes first. */
    private fun ideFollowsFile(): Boolean =
        when (val file = LocalFileSystem.getInstance().findFileByNioFile(path)) {
            null -> true
            else ->
                !ReadAction.computeBlocking<Boolean, RuntimeException> { hasOtherText(file) } &&
                    refreshedDocumentFollows(file)
        }

    /** The IDE keeps a text that is not on disk only in a loaded document. */
    private fun hasOtherText(file: VirtualFile): Boolean {
        val documents = FileDocumentManager.getInstance()
        val loaded = documents.getCachedDocument(file)
        return loaded != null &&
            (documents.isDocumentUnsaved(loaded) || !PsiDocumentManager.getInstance(project).isCommitted(loaded))
    }

    override fun write(expected: EditFileObservation.Content, original: ByteArray): AddDeclarationRollbackResult {
        val file =
            LocalFileSystem.getInstance().refreshAndFindFileByNioFile(path)
                ?: return rejected(AddDeclarationRollbackFailure.TARGET_UNAVAILABLE)
        return when (onEdt { writeUnderCommand(file, expected.bytes, original) }) {
            BoundaryWrite.DIVERGED -> rejected(AddDeclarationRollbackFailure.CONTENT_DIVERGED)
            BoundaryWrite.FAILED -> rejected(AddDeclarationRollbackFailure.WRITE_REJECTED)
            BoundaryWrite.WRITTEN -> checkedAfterWrite(file, original)
        }
    }

    /** The caller waits on another thread, which would get an [java.io.IOException] of this one in a wrapper. */
    private fun writeUnderCommand(file: VirtualFile, expected: ByteArray, original: ByteArray): BoundaryWrite =
        try {
            WriteCommandAction.writeCommandAction(project).withName("Kast restore the original of an edit").compute<
                BoundaryWrite,
                java.io.IOException,
            > {
                val ready =
                    project.isOpen &&
                        file.isValid &&
                        file.isWritable &&
                        !hasUnsavedProjectDocuments(project) &&
                        !hasOtherText(file) &&
                        holds(path, expected) &&
                        guard.consumeAtWriteBoundary() is Refinement.Refined
                if (ready) file.setBinaryContent(original)
                if (ready) BoundaryWrite.WRITTEN else BoundaryWrite.DIVERGED
            }
        } catch (failure: java.io.IOException) {
            log.warn("Kast edit restore write failed: ${failure.javaClass.name}")
            BoundaryWrite.FAILED
        }

    private fun checkedAfterWrite(file: VirtualFile, original: ByteArray): AddDeclarationRollbackResult {
        val sameText = refreshedDocumentFollows(file)
        return try {
            if (sameText && holds(path, original)) AddDeclarationRollbackResult.RolledBack
            else rejected(AddDeclarationRollbackFailure.WRITE_REJECTED)
        } catch (failure: java.io.IOException) {
            log.warn("Kast edit restore could not check its write: ${failure.javaClass.name}")
            rejected(AddDeclarationRollbackFailure.WRITE_REJECTED)
        }
    }

    private fun refreshedDocumentFollows(file: VirtualFile): Boolean {
        VfsUtil.markDirtyAndRefresh(false, false, false, file)
        return onEdt { documentFollows(file) }
    }

    /** Without a loaded document, the next read takes the text from the file. */
    private fun documentFollows(file: VirtualFile): Boolean =
        when (val loaded = FileDocumentManager.getInstance().getCachedDocument(file)) {
            null -> true
            else -> hasTextOf(file, loaded) || reloaded(loaded, file)
        }

    /**
     * The user can type between the write and this reload, and a reload would lose that text. An extension of the IDE
     * can also refuse a reload without a failure, so only the text of the document shows that it came from the file.
     */
    private fun reloaded(loaded: Document, file: VirtualFile): Boolean {
        val documents = FileDocumentManager.getInstance()
        if (documents.isDocumentUnsaved(loaded)) return false
        documents.reloadFromDisk(loaded, project)
        PsiDocumentManager.getInstance(project).commitDocument(loaded)
        return hasTextOf(file, loaded)
    }

    private fun hasTextOf(file: VirtualFile, loaded: Document): Boolean =
        !hasOtherText(file) && loaded.immutableCharSequence.contentEquals(LoadTextUtil.loadText(file))

    /** The IDE writes `FILE~` before it empties `FILE`, and an interrupted save leaves it. */
    override fun discardCopy(original: ByteArray) {
        val copy = path.resolveSibling("${path.fileName}~")
        if (!Files.isRegularFile(copy, NOFOLLOW_LINKS)) return
        val file = LocalFileSystem.getInstance().refreshAndFindFileByNioFile(copy)
        if (file != null) onEdt { deleteUnderCommand(file, copy, original) }
    }

    private fun deleteUnderCommand(file: VirtualFile, copy: Path, original: ByteArray) =
        try {
            WriteCommandAction.writeCommandAction(project).withName("Kast remove the copy of an edited file").run<
                java.io.IOException
            > {
                if (file.isValid && holds(copy, original)) file.delete(this)
            }
        } catch (failure: java.io.IOException) {
            log.warn("Kast edit restore left the copy of the original: ${failure.javaClass.name}")
        }

    private fun holds(file: Path, bytes: ByteArray): Boolean =
        Files.newInputStream(file).use { it.readNBytes(Math.addExact(bytes.size, 1)) }.contentEquals(bytes)

    private fun rejected(failure: AddDeclarationRollbackFailure): AddDeclarationRollbackResult {
        log.warn("Kast edit restore write rejected: ${failure.name}")
        return AddDeclarationRollbackResult.Rejected(failure)
    }

    private enum class BoundaryWrite {
        WRITTEN,
        DIVERGED,
        FAILED,
    }

    private companion object {
        val log: Logger = Logger.getInstance(HostedEditFile::class.java)
    }
}
