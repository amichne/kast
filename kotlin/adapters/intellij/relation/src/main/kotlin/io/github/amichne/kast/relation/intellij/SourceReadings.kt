package io.github.amichne.kast.relation.intellij

import com.intellij.openapi.module.Module
import com.intellij.openapi.project.Project
import com.intellij.openapi.vfs.VirtualFile
import com.intellij.psi.PsiClass
import com.intellij.psi.PsiElement
import com.intellij.psi.PsiMember
import com.intellij.psi.PsiMethod
import com.intellij.psi.PsiNamedElement
import com.intellij.psi.search.GlobalSearchScope
import com.intellij.psi.search.PsiShortNamesCache
import com.intellij.psi.util.InheritanceUtil
import io.github.amichne.kast.workspace.intellij.read.IntellijProjectSourceMembership
import org.jetbrains.kotlin.asJava.elements.KtLightElement
import org.jetbrains.kotlin.asJava.toLightClass
import org.jetbrains.kotlin.idea.stubindex.KotlinClassShortNameIndex
import org.jetbrains.kotlin.idea.stubindex.KotlinFunctionShortNameIndex
import org.jetbrains.kotlin.idea.stubindex.KotlinPropertyShortNameIndex
import org.jetbrains.kotlin.idea.stubindex.KotlinTypeAliasShortNameIndex
import org.jetbrains.kotlin.psi.KtCallableDeclaration
import org.jetbrains.kotlin.psi.KtConstructor
import org.jetbrains.kotlin.psi.KtNamedDeclaration
import org.jetbrains.kotlin.psi.psiUtil.containingClassOrObject

/** What two modules see. A declaration can be in [own] and not in [other]. */
internal class Views(val own: GlobalSearchScope, val other: GlobalSearchScope)

/** What each module that compiles [file] sees. IntelliJ resolves the names in the file for [reader] only. */
internal class SourceReadings(private val project: Project, file: VirtualFile) {
    private val readingModule: Module? = IntellijProjectSourceMembership.reader(project, file)

    val reader: GlobalSearchScope? = readingModule?.visible()
    val others: List<GlobalSearchScope> =
        IntellijProjectSourceMembership.owners(project, file).filter { it != readingModule }.map { it.visible() }

    /** Whether [name] in the file, which is [target] for the reader, can be another declaration for another module. */
    fun canDiffer(name: String, target: PsiElement?): Boolean = others.any { other ->
        reader == null ||
            hasOwnRival(Views(own = other, other = reader), name, target) ||
            (target == null || !other.sees(target)) && hasOwnRival(Views(own = reader, other = other), name, target)
    }

    /**
     * Whether one of [views] has a declaration with [name] that the other one does not have, and that a use of [target]
     * can bind to. Two versions of a library declare the same function when its name and its parameters are equal.
     */
    fun hasOwnRival(views: Views, name: String, target: PsiElement?): Boolean {
        val added = views.own.intersectWith(GlobalSearchScope.notScope(views.other))
        val rivals = declared(name, added).filter { it.rivals(target) }
        val shared =
            if (rivals.isEmpty()) emptySet() else declared(name, views.other).mapTo(hashSetOf()) { it.signature() }
        return rivals.any { it.signature() !in shared }
    }

    private fun declared(name: String, scope: GlobalSearchScope): List<PsiNamedElement> {
        val java = PsiShortNamesCache.getInstance(project)
        val kotlin =
            KotlinFunctionShortNameIndex[name, project, scope] +
                KotlinPropertyShortNameIndex[name, project, scope] +
                KotlinClassShortNameIndex[name, project, scope] +
                KotlinTypeAliasShortNameIndex[name, project, scope]
        val inJava =
            java.getMethodsByName(name, scope).toList<PsiMember>() +
                java.getFieldsByName(name, scope) +
                java.getClassesByName(name, scope)
        return kotlin + inJava.filterIsInstance<PsiNamedElement>().filter { it !is KtLightElement<*, *> }
    }

    private fun Module.visible(): GlobalSearchScope = getModuleWithDependenciesAndLibrariesScope(true)

    private fun GlobalSearchScope.sees(target: PsiElement): Boolean =
        target.containingFile?.virtualFile?.let(::contains) == true
}

/**
 * Whether a name that is [target] in one module can be this declaration in another one. A member wins over a
 * declaration outside its class, so only a member of a class above or below its own can take its place.
 */
private fun PsiNamedElement.rivals(target: PsiElement?): Boolean {
    val owner = target?.memberOwner()
    val own = memberOwner()
    return when {
        owner == null -> true
        own == null -> false
        else -> own.qualifiedName in owner.selfAndSupers() || owner.qualifiedName in own.selfAndSupers()
    }
}

/** The class of a member. A constructor and a nested class are used by the name of a class, as at the top level. */
private fun PsiElement.memberOwner(): PsiClass? =
    when (this) {
        is KtConstructor<*> -> null
        is KtCallableDeclaration -> containingClassOrObject?.toLightClass()
        is PsiClass -> null
        is PsiMethod -> containingClass?.takeUnless { isConstructor }
        is PsiMember -> containingClass
        else -> null
    }

private fun PsiClass.selfAndSupers(): Set<String?> =
    (InheritanceUtil.getSuperClasses(this) + this).mapTo(hashSetOf()) { it.qualifiedName }

private data class DeclaredSignature(val name: String?, val receiver: String?, val parameters: List<String?>)

private fun PsiNamedElement.signature(): DeclaredSignature =
    when (this) {
        is KtCallableDeclaration ->
            DeclaredSignature(
                fqName?.asString(),
                receiverTypeReference?.text,
                valueParameters.map { it.typeReference?.text },
            )
        is KtNamedDeclaration -> DeclaredSignature(fqName?.asString(), null, emptyList())
        is PsiClass -> DeclaredSignature(qualifiedName, null, emptyList())
        is PsiMethod ->
            DeclaredSignature(
                "${containingClass?.qualifiedName}.$name",
                null,
                parameterList.parameters.map { it.type.canonicalText },
            )
        is PsiMember -> DeclaredSignature("${containingClass?.qualifiedName}.$name", null, emptyList())
        else -> DeclaredSignature(name, null, emptyList())
    }
