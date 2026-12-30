package io.github.amichne.kast.relation.intellij

import com.intellij.openapi.project.Project
import com.intellij.openapi.vfs.LocalFileSystem
import com.intellij.openapi.vfs.VirtualFile
import com.intellij.psi.PsiNamedElement
import java.nio.file.Path

/**
 * The compiler facts of a source folder that several modules compile. IntelliJ reads the folder for one of them. A name
 * in the folder can be a use of the subject in another module only: the reading module does not see the subject, or it
 * also sees a declaration with the same name, such as an overload, that the other module does not see.
 */
internal class SharedFolderFacts(private val subject: PsiNamedElement, private val names: Set<String>) {
    private val project: Project = subject.project
    private val declared: VirtualFile? = subject.containingFile?.virtualFile

    /**
     * Each of [names] that can be such a use in [folder]. Without the folder or a file of the subject, nothing proves
     * that the reading module sees the subject, so each name can be one.
     */
    fun openNames(folder: Path): Set<String> {
        val directory = LocalFileSystem.getInstance().findFileByNioFile(folder)
        return if (directory == null || declared == null) names
        else openNames(SourceReadings(project, directory), declared)
    }

    private fun openNames(readings: SourceReadings, declared: VirtualFile): Set<String> {
        val others = readings.others.filter { it.contains(declared) }
        val reader = readings.reader
        return when {
            others.isEmpty() -> emptySet()
            reader == null || !reader.contains(declared) -> names
            else ->
                names.filterTo(linkedSetOf()) { name ->
                    others.any { readings.hasOwnRival(Views(own = reader, other = it), name, subject) }
                }
        }
    }
}
