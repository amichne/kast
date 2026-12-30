package io.github.amichne.kast.relation.intellij

import com.intellij.openapi.module.Module
import com.intellij.openapi.project.Project
import com.intellij.openapi.vfs.LocalFileSystem
import com.intellij.openapi.vfs.VirtualFile
import com.intellij.psi.PsiNamedElement
import com.intellij.psi.search.GlobalSearchScope
import com.intellij.psi.search.PsiShortNamesCache
import io.github.amichne.kast.workspace.intellij.read.IntellijProjectSourceMembership
import java.nio.file.Path
import org.jetbrains.kotlin.idea.stubindex.KotlinClassShortNameIndex
import org.jetbrains.kotlin.idea.stubindex.KotlinFunctionShortNameIndex
import org.jetbrains.kotlin.idea.stubindex.KotlinPropertyShortNameIndex
import org.jetbrains.kotlin.idea.stubindex.KotlinTypeAliasShortNameIndex

/**
 * The compiler facts of a source folder that several modules compile. IntelliJ reads the folder for one of them. A name
 * in the folder can be a use of the subject in another module only: the reading module does not see the subject, or it
 * also sees a declaration with one of [names], such as an overload, that the other module does not see.
 */
internal class SharedFolderFacts(subject: PsiNamedElement, private val names: Set<String>) {
    private val project: Project = subject.project
    private val declared: VirtualFile? = subject.containingFile?.virtualFile

    /** Without the folder or a file of the subject, nothing proves that the reading module sees the subject. */
    fun canMissSubject(folder: Path): Boolean =
        when (val directory = LocalFileSystem.getInstance().findFileByNioFile(folder)) {
            null -> true
            else -> canMissSubject(directory)
        }

    private fun canMissSubject(directory: VirtualFile): Boolean {
        val reader = IntellijProjectSourceMembership.reader(project, directory)?.visible()
        return declared == null ||
            IntellijProjectSourceMembership.owners(project, directory)
                .map { it.visible() }
                .filter { it != reader && it.contains(declared) }
                .any { other -> reader == null || !reader.contains(declared) || reader.declaresMoreThan(other) }
    }

    private fun GlobalSearchScope.declaresMoreThan(other: GlobalSearchScope): Boolean {
        val added = intersectWith(GlobalSearchScope.notScope(other))
        return names.any { isDeclared(it, added) }
    }

    /** Each index stops at its first declaration, and then it gives false. */
    private fun isDeclared(name: String, scope: GlobalSearchScope): Boolean {
        val java = PsiShortNamesCache.getInstance(project)
        return !KotlinFunctionShortNameIndex.processElements(name, project, scope) { false } ||
            !KotlinPropertyShortNameIndex.processElements(name, project, scope) { false } ||
            !KotlinClassShortNameIndex.processElements(name, project, scope) { false } ||
            !KotlinTypeAliasShortNameIndex.processElements(name, project, scope) { false } ||
            !java.processMethodsWithName(name, scope) { false } ||
            !java.processFieldsWithName(name, { false }, scope, null) ||
            !java.processClassesWithName(name, { false }, scope, null)
    }

    private fun Module.visible(): GlobalSearchScope = getModuleWithDependenciesAndLibrariesScope(true)
}
