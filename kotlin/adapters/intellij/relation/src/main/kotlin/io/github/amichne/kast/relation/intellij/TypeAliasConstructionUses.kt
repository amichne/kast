package io.github.amichne.kast.relation.intellij

import com.intellij.psi.PsiClass
import com.intellij.psi.PsiMethod
import com.intellij.psi.PsiNamedElement
import com.intellij.psi.PsiReference
import com.intellij.psi.search.GlobalSearchScope
import com.intellij.psi.util.PsiTreeUtil
import io.github.amichne.kast.relation.contract.RelationMeaning
import io.github.amichne.kast.workspace.intellij.read.IntellijReadObservation
import org.jetbrains.kotlin.idea.stubindex.KotlinTypeAliasByExpansionShortNameIndex
import org.jetbrains.kotlin.psi.KtClassOrObject
import org.jetbrains.kotlin.psi.KtConstructor
import org.jetbrains.kotlin.psi.KtTypeAlias

/**
 * A typealias constructs the class it expands to: `Alias(1)` and `::Alias` call a constructor of that class. Native
 * reference search for the class or its constructor never lists a name spelled as the alias, so a callers read of a
 * class and each read of a constructor also search each typealias that can expand to the class. The expansion index
 * lists every typealias whose expansion names the class, and an alias of such an alias, by short name; a typealias that
 * native search shows naming the class enters too. Each use of an alias enters the inventory, and confirmation still
 * proves the compiler's resolved constructor, so a typealias of another class with the same short name contributes
 * nothing.
 */
internal class TypeAliasConstructionUses(subject: PsiNamedElement, meaning: RelationMeaning) {
    private val constructed =
        when (meaning) {
            RelationMeaning.Callers -> ConstructedClass.of(subject)
            // A name of a typealias is not a name of its class, but it names the constructor that it calls.
            RelationMeaning.References -> ConstructedClass.ofConstructor(subject)
            RelationMeaning.TypeUses,
            RelationMeaning.Callees,
            RelationMeaning.Implementations,
            RelationMeaning.Inheritors,
            RelationMeaning.Overrides,
            RelationMeaning.Supers -> ConstructedClass.None
        }
    private val aliases = linkedSetOf<KtTypeAlias>()

    /** A typealias whose expansion names the class, as native search reports it, enters even under an import alias. */
    fun observe(reference: PsiReference) {
        if (constructed == ConstructedClass.None) return
        val alias = PsiTreeUtil.getParentOfType(reference.element, KtTypeAlias::class.java, false) ?: return
        if (alias.getTypeReference()?.textRange?.contains(reference.element.textRange) == true) aliases += alias
    }

    fun forEach(
        observation: IntellijReadObservation,
        scope: GlobalSearchScope,
        admission: NativeRelationScopeAdmission,
        process: (PsiReference) -> Boolean,
    ): Boolean =
        when (val target = constructed) {
            ConstructedClass.None -> true
            is ConstructedClass.Found ->
                try {
                    forEachAlias(target.declaration, admission) { alias ->
                        observation.forEachReference(alias, scope, admission) { reference ->
                            observe(reference)
                            process(reference)
                        }
                    }
                } catch (_: NativeRelationScopeStopped) {
                    false
                }
        }

    /** Each alias once, until no alias that the index or a search shows is left. An alias of an alias is an alias. */
    private fun forEachAlias(
        target: PsiNamedElement,
        admission: NativeRelationScopeAdmission,
        search: (KtTypeAlias) -> Boolean,
    ): Boolean {
        val indexed = hashSetOf<String>()
        val searched = hashSetOf<KtTypeAlias>()
        fun expand(name: String?) {
            if (name != null && indexed.add(name)) aliases += expansions(name, target)
        }
        expand(target.name)
        while (true) {
            admission.check()
            aliases.toList().forEach { expand(it.name) }
            val next = aliases.firstOrNull { it !in searched } ?: return true
            searched += next
            if (!search(next)) return false
        }
    }

    /** Every typealias declaration whose expansion has [name] as its short name, in a stable order. */
    private fun expansions(name: String, target: PsiNamedElement): List<KtTypeAlias> =
        KotlinTypeAliasByExpansionShortNameIndex[name, target.project, GlobalSearchScope.allScope(target.project)]
            .sortedWith(compareBy({ it.containingFile.virtualFile?.path.orEmpty() }, { it.textOffset }))
}

/** The class whose constructors a callers read of a subject reads. */
private sealed interface ConstructedClass {
    data object None : ConstructedClass

    data class Found(val declaration: PsiNamedElement) : ConstructedClass

    companion object {
        /** A class constructs itself and a constructor constructs its class; any other declaration constructs none. */
        fun of(subject: PsiNamedElement): ConstructedClass =
            when (subject) {
                is KtClassOrObject -> Found(subject)
                is PsiClass -> Found(subject)
                else -> ofConstructor(subject)
            }

        fun ofConstructor(subject: PsiNamedElement): ConstructedClass =
            when (subject) {
                is KtConstructor<*> -> Found(subject.getContainingClassOrObject())
                is PsiMethod -> subject.containingClass?.takeIf { subject.isConstructor }?.let(::Found) ?: None
                else -> None
            }
    }
}
