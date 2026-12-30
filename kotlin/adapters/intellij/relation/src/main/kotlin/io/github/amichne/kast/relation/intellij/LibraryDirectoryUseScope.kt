package io.github.amichne.kast.relation.intellij

import com.intellij.psi.PsiElement
import com.intellij.psi.search.GlobalSearchScope
import com.intellij.psi.search.SearchScope
import com.intellij.psi.search.UseScopeEnlarger
import io.github.amichne.kast.workspace.intellij.read.IntellijProjectSourceMembership

/**
 * IntelliJ looks for the uses of a declaration in the module whose content holds its file, and in the modules that
 * depend on that module. A library can be a directory of class files in this content, and a module that reads it needs
 * no such dependency. This adds the project to each search for a declaration of such a library.
 */
class LibraryDirectoryUseScope : UseScopeEnlarger() {
    override fun getAdditionalUseScope(element: PsiElement): SearchScope? {
        val file = element.containingFile?.virtualFile
        return if (
            file != null && IntellijProjectSourceMembership.isCompiledLibraryFileInContent(element.project, file)
        )
            GlobalSearchScope.projectScope(element.project)
        else null
    }
}
