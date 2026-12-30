package io.github.amichne.kast.relation.intellij

import com.intellij.openapi.module.Module
import com.intellij.openapi.project.Project
import com.intellij.openapi.vfs.LocalFileSystem
import com.intellij.openapi.vfs.VirtualFile
import com.intellij.psi.PsiNamedElement
import io.github.amichne.kast.workspace.intellij.read.IntellijProjectSourceMembership
import java.nio.file.Path

/**
 * The compiler facts of a source folder that several modules compile. IntelliJ reads the folder for one of them, so a
 * name in it cannot resolve to a declaration that only another one sees.
 */
internal class SharedFolderFacts(subject: PsiNamedElement) {
    private val project: Project = subject.project
    private val declared: VirtualFile? = subject.containingFile?.virtualFile

    /** Without the folder or a file of the subject, nothing proves that the reading module sees the subject. */
    fun canMissSubject(folder: Path): Boolean =
        when (val directory = LocalFileSystem.getInstance().findFileByNioFile(folder)) {
            null -> true
            else -> canMissSubject(directory)
        }

    private fun canMissSubject(directory: VirtualFile): Boolean {
        val reader = IntellijProjectSourceMembership.reader(project, directory)
        return declared == null ||
            IntellijProjectSourceMembership.owners(project, directory).any { it != reader && it.sees(declared) } &&
                (reader == null || !reader.sees(declared))
    }

    private fun Module.sees(file: VirtualFile): Boolean =
        getModuleWithDependenciesAndLibrariesScope(true).contains(file)
}
