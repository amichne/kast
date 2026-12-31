package io.github.amichne.kast.relation.intellij

import com.intellij.psi.PsiElement
import com.intellij.psi.search.GlobalSearchScope
import com.intellij.psi.search.LocalSearchScope
import com.intellij.psi.search.SearchScope
import com.intellij.psi.search.UseScopeEnlarger
import io.github.amichne.kast.workspace.intellij.read.IntellijProjectSourceMembership

/**
 * Two Gradle projects can compile one source folder. IntelliJ resolves a use of its declarations in both modules, but
 * it looks for the uses in one of the modules and in the modules that depend on that one. This adds the other modules
 * of the folder and their dependents to each search. A declaration that only its own file can name keeps its scope.
 */
class SharedFolderUseScope : UseScopeEnlarger() {
    override fun getAdditionalUseScope(element: PsiElement): SearchScope? =
        element.containingFile
            ?.virtualFile
            ?.let { IntellijProjectSourceMembership.owners(element.project, it) }
            ?.takeIf { it.size > 1 && element.useScope !is LocalSearchScope }
            ?.let { modules -> GlobalSearchScope.union(modules.map(GlobalSearchScope::moduleWithDependentsScope)) }
}
