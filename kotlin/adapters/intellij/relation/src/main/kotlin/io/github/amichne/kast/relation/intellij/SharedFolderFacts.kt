package io.github.amichne.kast.relation.intellij

import com.intellij.openapi.project.Project
import com.intellij.openapi.vfs.LocalFileSystem
import com.intellij.openapi.vfs.VirtualFile
import com.intellij.psi.PsiFile
import com.intellij.psi.PsiManager
import com.intellij.psi.PsiNamedElement
import com.intellij.psi.PsiReference
import com.intellij.psi.search.FileTypeIndex
import com.intellij.psi.search.GlobalSearchScopesCore
import com.intellij.psi.search.PsiSearchHelper
import com.intellij.psi.util.PsiTreeUtil
import com.intellij.util.CommonProcessors
import java.nio.file.Path
import org.jetbrains.kotlin.idea.KotlinFileType
import org.jetbrains.kotlin.idea.references.KtReference
import org.jetbrains.kotlin.idea.references.KtSimpleNameReference
import org.jetbrains.kotlin.psi.KtFile

/** What the rows of a read are. */
internal enum class SubjectRows(val hasOwnSyntax: Boolean, val areDeclarations: Boolean) {
    /** Declarations that override or implement the subject, which a parameter type can decide without a use. */
    DEFINITIONS(hasOwnSyntax = false, areDeclarations = true),
    NAMED_USES(hasOwnSyntax = false, areDeclarations = false),

    /** Uses that Kotlin can also write without the name of the subject, as an operator. */
    NAMED_USES_OR_SYNTAX(hasOwnSyntax = true, areDeclarations = false),
}

/**
 * The compiler facts of a source folder that several modules compile. IntelliJ reads the folder for one of them. A name
 * in the folder can be a use of the subject in another module only: the reading module does not see the subject, it
 * also sees a declaration with the same name that the other module does not see, or the two choose another overload. A
 * declaration there overrides or implements the subject by the types of its parameters, so it is open where another
 * module can have another type for one of them.
 */
internal class SharedFolderFacts(
    private val subject: PsiNamedElement,
    private val names: Set<String>,
    private val rows: SubjectRows,
) {
    private val project: Project = subject.project
    private val declared: VirtualFile? = subject.containingFile?.virtualFile

    /**
     * Each of [names] that can be such a use in [folder]. Without the folder or a file of the subject, nothing proves
     * that the reading module sees the subject, so each name can be one.
     */
    fun openNames(folder: Path): Set<String> {
        val directory = LocalFileSystem.getInstance().findFileByNioFile(folder)
        return if (directory == null || declared == null) names else openNames(directory, declared)
    }

    private fun openNames(folder: VirtualFile, declared: VirtualFile): Set<String> {
        val readings = SourceReadings(project, folder)
        val others = readings.others.filter { it.contains(declared) }
        val reader = readings.reader
        return when {
            others.isEmpty() -> emptySet()
            reader == null || !reader.contains(declared) -> names
            names.any { readings.hasChoice(it) } &&
                (rows.areDeclarations && names.any(readings::hasVaryingOverload) || missesUse(readings, folder)) ->
                names
            else ->
                names.filterTo(linkedSetOf()) { name ->
                    others.any { readings.hasOwnRival(Views(own = reader, other = it), name, subject) }
                }
        }
    }

    private fun missesUse(readings: SourceReadings, folder: VirtualFile): Boolean =
        filesWithUse(folder).any { file ->
            val written = file.writtenNames()
            PsiTreeUtil.collectElements(file) { true }
                .any { element ->
                    element.references.any { it.canName(written) && readings.missesUse(it, subject) }
                }
        }

    private fun filesWithUse(folder: VirtualFile): Set<PsiFile> {
        val scope = GlobalSearchScopesCore.directoryScope(project, folder, true)
        val files = linkedSetOf<PsiFile>()
        // The search ends when the processor gives false, and a file can have more than one of the names.
        val addEach = CommonProcessors.CollectProcessor(files)
        for (name in names) PsiSearchHelper.getInstance(project).processAllFilesWithWord(name, scope, addEach, true)
        if (rows.hasOwnSyntax)
            FileTypeIndex.getFiles(KotlinFileType.INSTANCE, scope).mapNotNullTo(files) {
                PsiManager.getInstance(project).findFile(it)
            }
        return files
    }

    /** [names], and each other name that an import of this file gives to one of them. */
    private fun PsiFile.writtenNames(): Set<String> =
        names +
            (this as? KtFile)
                ?.importDirectives
                .orEmpty()
                .filter { it.importedFqName?.shortName()?.asString() in names }
                .mapNotNull { it.aliasName }

    private fun PsiReference.canName(written: Set<String>): Boolean =
        when (this) {
            is KtSimpleNameReference -> rows.hasOwnSyntax || expression.getReferencedName() in written
            is KtReference -> rows.hasOwnSyntax
            else -> canonicalText.substringAfterLast('.') in written
        }
}
