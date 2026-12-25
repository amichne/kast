package io.github.amichne.kast.relation.intellij

import com.intellij.openapi.project.Project
import com.intellij.psi.PsiElement
import com.intellij.psi.PsiMember
import com.intellij.psi.PsiModifier
import com.intellij.psi.PsiRecordComponent
import com.intellij.psi.search.GlobalSearchScope
import com.intellij.psi.search.SearchScope
import com.intellij.psi.search.UseScopeEnlarger
import org.jetbrains.kotlin.idea.KotlinFileType

/**
 * IntelliJ looks for the uses of a package-private Java declaration in the directories of its package. A Kotlin file
 * can declare that package in any directory, and it then sees the declaration. This adds the Kotlin files of the
 * project to each search for such a declaration, and resolution excludes the files of other packages.
 */
class KotlinPackageUseScope : UseScopeEnlarger() {
    override fun getAdditionalUseScope(element: PsiElement): SearchScope? =
        if (element is PsiMember && element.isSeenThroughPackage()) kotlinSourceOf(element.project) else null

    private fun kotlinSourceOf(project: Project): SearchScope =
        GlobalSearchScope.getScopeRestrictedByFileTypes(
            GlobalSearchScope.projectScope(project),
            KotlinFileType.INSTANCE,
        )
}

/** Whether the package decides which code sees this member. Kotlin sees no private member of a Java class. */
internal fun PsiMember.isSeenThroughPackage(): Boolean {
    // The field of a record component is private, and each use outside the record calls its accessor.
    val declared = if (this is PsiRecordComponent) containingClass else this
    val around = generateSequence(declared) { it.containingClass }.toList()
    return around.none { it.hasModifierProperty(PsiModifier.PRIVATE) } &&
        around.any {
            it.hasModifierProperty(PsiModifier.PACKAGE_LOCAL) || it.hasModifierProperty(PsiModifier.PROTECTED)
        }
}
