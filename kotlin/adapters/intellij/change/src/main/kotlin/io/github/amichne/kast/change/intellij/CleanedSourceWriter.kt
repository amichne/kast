package io.github.amichne.kast.change.intellij

import com.intellij.openapi.command.WriteCommandAction
import com.intellij.openapi.diagnostic.Logger
import com.intellij.openapi.project.Project
import com.intellij.openapi.vfs.LargeFileWriteRequestor
import com.intellij.openapi.vfs.LocalFileSystem
import com.intellij.openapi.vfs.VfsUtil
import com.intellij.openapi.vfs.VirtualFile
import com.intellij.psi.PsiDocumentManager
import io.github.amichne.kast.kernel.Refinement
import io.github.amichne.kast.workspace.intellij.read.hosted.HostedPreWriteObservation
import java.io.IOException
import java.nio.file.Files
import java.nio.file.LinkOption.NOFOLLOW_LINKS
import java.nio.file.Path

/** The new bytes of one file. They come from [inspected], so they are wrong for a file with any other content. */
class CleanedSource(val path: Path, val inspected: ByteArray, val cleaned: ByteArray)

sealed interface CleanedSourceWrite {
    /** Each file has its new content, except the ones in [failed], which keep their earlier content. */
    data class Written(val failed: Set<Path>) : CleanedSourceWrite

    /** A file or the workspace is not as it was at the inspection. No file changed. */
    data object SourceChanged : CleanedSourceWrite
}

/**
 * Writes the result of a cleanup. [observation] permits one write, and only while its read is current.
 *
 * All files are compared before the first one changes. Each file is then replaced as a whole, so a stop of the process
 * leaves every file with either its earlier or its new content, and the next cleanup continues from there.
 */
fun writeCleanedSources(
    project: Project,
    sources: List<CleanedSource>,
    observation: HostedPreWriteObservation,
): CleanedSourceWrite {
    val written: CleanedSourceWrite = onEdt {
        WriteCommandAction.writeCommandAction(project).withName("Kast inspection cleanup").compute<
            CleanedSourceWrite,
            RuntimeException,
        > {
            if (permitsWrite(project, sources, observation))
                CleanedSourceWrite.Written(sources.filterNot(::replaced).map { it.path }.toSet())
            else CleanedSourceWrite.SourceChanged
        }
    }
    when (written) {
        CleanedSourceWrite.SourceChanged -> Unit
        is CleanedSourceWrite.Written -> followFiles(project, sources.map { it.path })
    }
    return written
}

/** Runs inside the write action, so no thread of the IDE can change a text between this check and the write. */
private fun permitsWrite(
    project: Project,
    sources: List<CleanedSource>,
    observation: HostedPreWriteObservation,
): Boolean =
    project.isOpen &&
        !hasUnsavedProjectDocuments(project) &&
        !PsiDocumentManager.getInstance(project).hasUncommitedDocuments() &&
        sources.all { holds(it.path, it.inspected) } &&
        observation.consumeAtWriteBoundary() is Refinement.Refined

private fun holds(path: Path, bytes: ByteArray): Boolean =
    try {
        Files.isRegularFile(path, NOFOLLOW_LINKS) &&
            Files.newInputStream(path).use { it.readNBytes(Math.addExact(bytes.size, 1)) }.contentEquals(bytes)
    } catch (_: IOException) {
        false
    }

private fun replaced(source: CleanedSource): Boolean =
    try {
        val file = LocalFileSystem.getInstance().findFileByNioFile(source.path)
        file?.setBinaryContent(source.cleaned, UNSET_STAMP, UNSET_STAMP, ReplacesWholeFile)
        file != null
    } catch (failure: IOException) {
        log.warn("Kast inspection cleanup could not write a file: ${failure.javaClass.name}")
        false
    }

/** For this requestor, IntelliJ writes a second file and renames it over the first one. */
private object ReplacesWholeFile : LargeFileWriteRequestor

private const val UNSET_STAMP = -1L

/** The IDE reads the new content now, so the next request of the workspace does not see the earlier one. */
private fun followFiles(project: Project, paths: List<Path>) {
    val files: List<VirtualFile> = paths.mapNotNull { LocalFileSystem.getInstance().refreshAndFindFileByNioFile(it) }
    if (files.isEmpty()) return
    for (file in files) VfsUtil.markDirtyAndRefresh(false, false, false, file)
    onEdt { PsiDocumentManager.getInstance(project).commitAllDocuments() }
}

private val log: Logger = Logger.getInstance(CleanedSourceWrite::class.java)
