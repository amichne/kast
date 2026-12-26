package io.github.amichne.kast.relation.intellij

import com.intellij.psi.PsiElement
import com.intellij.psi.PsiMethod
import com.intellij.psi.PsiNamedElement
import com.intellij.psi.PsiReference
import com.intellij.psi.search.GlobalSearchScope
import com.intellij.psi.util.PsiTreeUtil
import io.github.amichne.kast.relation.contract.RelationMeaning
import io.github.amichne.kast.workspace.intellij.read.IntellijReadObservation
import io.github.amichne.kast.workspace.intellij.read.observedAnalyze
import org.jetbrains.kotlin.idea.base.psi.kotlinFqName
import org.jetbrains.kotlin.idea.references.mainReference
import org.jetbrains.kotlin.name.FqName
import org.jetbrains.kotlin.psi.KtConstructor
import org.jetbrains.kotlin.psi.KtImportDirective
import org.jetbrains.kotlin.psi.KtNameReferenceExpression
import org.jetbrains.kotlin.psi.psiUtil.getQualifiedElementSelector
import org.jetbrains.kotlin.psi.psiUtil.getStrictParentOfType

/**
 * After `import a.Box as Crate`, `Crate(1)` and `::Crate` call a constructor of `Box`. Native reference search follows
 * an import alias for the class, but not for its constructor. The import names the class, so the word index gives the
 * files that can hold such an alias, and the alias has effect in its own file only. Each call and callable reference of
 * the alias there enters the inventory, and confirmation still proves the compiler's resolved constructor. An import of
 * another class with the same short name, and a use of the alias that names no constructor, such as a type, spend no
 * candidate capacity.
 */
internal class ImportAliasConstructionUses(subject: PsiNamedElement, meaning: RelationMeaning) {
    private val imported = ImportedClass.of(subject, meaning)
    private val observed = hashSetOf<PsiElement>()

    /** Another search may already give a use of the alias; such a use does not enter the inventory again. */
    fun observe(reference: PsiReference) {
        when (imported) {
            ImportedClass.None -> Unit
            is ImportedClass.Named -> observed += reference.element
        }
    }

    fun forEach(
        observation: IntellijReadObservation,
        scope: GlobalSearchScope,
        admission: NativeRelationScopeAdmission,
        process: (PsiReference) -> Boolean,
    ): Boolean =
        when (val named = imported) {
            ImportedClass.None -> true
            is ImportedClass.Named -> {
                val imports =
                    KotlinNameSearch(
                        name = named.name.shortName(),
                        scope = scope,
                        eligible = { it.getStrictParentOfType<KtImportDirective>()?.aliases(named.name) == true },
                    )
                observation.forEachKotlinName(named.declaration.project, imports, admission) { site ->
                    val directive = site.getStrictParentOfType<KtImportDirective>()
                    directive == null ||
                        !observation.canImport(directive, named) ||
                        directive.aliasUses().filter(observed::add).all { process(it.mainReference) }
                }
            }
        }

    private fun KtImportDirective.aliases(name: FqName): Boolean =
        aliasName != null && importedFqName?.shortName() == name.shortName()

    /**
     * An import path with another qualifier can still give the class, for example through a subclass that inherits a
     * nested class. K2 then decides it. A path that K2 cannot resolve stays, because it excludes nothing.
     */
    private fun IntellijReadObservation.canImport(directive: KtImportDirective, named: ImportedClass.Named): Boolean {
        if (directive.importedFqName == named.name) return true
        val path = directive.importedReference?.getQualifiedElementSelector()
        if (path !is KtNameReferenceExpression) return true
        val targets = observedAnalyze(path) { path.mainReference.resolveToSymbols().map { it.psi?.navigationElement } }
        return targets.isEmpty() || named.declaration.navigationElement in targets
    }

    private fun KtImportDirective.aliasUses(): List<KtNameReferenceExpression> =
        PsiTreeUtil.collectElementsOfType(containingFile, KtNameReferenceExpression::class.java).filter {
            it.getReferencedName() == aliasName && (it.isCallCallee() || it.isCallableReferenceName())
        }
}

/** The class that an import must name so that its alias can call the subject. */
private sealed interface ImportedClass {
    data object None : ImportedClass

    data class Named(val declaration: PsiNamedElement, val name: FqName) : ImportedClass

    companion object {
        fun of(subject: PsiNamedElement, meaning: RelationMeaning): ImportedClass =
            when (meaning) {
                RelationMeaning.References,
                RelationMeaning.Callers -> constructed(subject)
                RelationMeaning.TypeUses,
                RelationMeaning.Callees,
                RelationMeaning.Implementations,
                RelationMeaning.Inheritors,
                RelationMeaning.Overrides,
                RelationMeaning.Supers -> None
            }

        private fun constructed(subject: PsiNamedElement): ImportedClass {
            val owner =
                when (subject) {
                    is KtConstructor<*> -> subject.getContainingClassOrObject()
                    is PsiMethod -> subject.containingClass?.takeIf { subject.isConstructor }
                    else -> null
                }
            // A class without a qualified name is local, so no import can name it.
            val name = owner?.kotlinFqName
            return if (owner == null || name == null) None else Named(owner, name)
        }
    }
}
