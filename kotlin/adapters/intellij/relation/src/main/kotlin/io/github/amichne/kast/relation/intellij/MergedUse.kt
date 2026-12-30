@file:OptIn(org.jetbrains.kotlin.analysis.api.KaExperimentalApi::class)

package io.github.amichne.kast.relation.intellij

import com.intellij.psi.PsiMember
import com.intellij.psi.PsiModifier
import com.intellij.psi.PsiNamedElement
import io.github.amichne.kast.relation.contract.RelationEndpoint
import io.github.amichne.kast.workspace.intellij.read.IntellijReadObservation
import io.github.amichne.kast.workspace.intellij.read.observedAnalyze
import org.jetbrains.kotlin.analysis.api.KaSession
import org.jetbrains.kotlin.analysis.api.components.allOverriddenSymbols
import org.jetbrains.kotlin.analysis.api.components.containingDeclaration
import org.jetbrains.kotlin.analysis.api.components.fakeOverrideOriginal
import org.jetbrains.kotlin.analysis.api.components.memberScope
import org.jetbrains.kotlin.analysis.api.symbols.KaCallableSymbol
import org.jetbrains.kotlin.analysis.api.symbols.KaClassSymbol
import org.jetbrains.kotlin.analysis.api.symbols.KaSymbol
import org.jetbrains.kotlin.analysis.api.symbols.KaSymbolOrigin
import org.jetbrains.kotlin.analysis.api.symbols.KaSyntheticJavaPropertySymbol
import org.jetbrains.kotlin.analysis.api.symbols.markers.KaNamedSymbol
import org.jetbrains.kotlin.idea.references.KtReference
import org.jetbrains.kotlin.psi.KtCallableDeclaration
import org.jetbrains.kotlin.psi.KtClass
import org.jetbrains.kotlin.psi.KtNameReferenceExpression
import org.jetbrains.kotlin.psi.psiUtil.containingClass
import org.jetbrains.kotlin.psi.psiUtil.isPrivate

/** What K2 proves about the inherited declarations that one use names together. */
internal sealed interface MergedUse {
    /** The use names each of [declarations]. Most uses name one declaration and give none here. */
    data class Proven(val declarations: List<PsiNamedElement>) : MergedUse

    /** No source declares the target, and K2 does not say which declarations it inherits. */
    data object Unproven : MergedUse
}

/**
 * A type that inherits one member from two supertypes, and does not override it, has a member that the compiler merges.
 * A class that implements a type with `by` has a member that the compiler writes. PSI gives such a member the source of
 * only one inherited declaration, so the platform search finds a use through that type for this declaration and drops
 * it for each other one.
 */
internal fun IntellijReadObservation.mergedUse(reference: KtReference): MergedUse =
    observedAnalyze(reference.element) {
        val merged =
            reference.resolveToSymbols().flatMap { calledSymbols(it, reference) }.filter { it.hasNoSourceOfItsOwn() }
        val inherited = merged.map { inheritedDeclarations(it) }
        if (inherited.any { it.isEmpty() }) MergedUse.Unproven
        else MergedUse.Proven(inherited.flatten().mapNotNull { it.psi as? PsiNamedElement })
    }

/** Kotlin property syntax names a property that has no source, and calls the Java accessors behind it. */
private fun KaSession.calledSymbols(symbol: KaSymbol, reference: KtReference): List<KaCallableSymbol> {
    val site = reference.element
    return when {
        symbol is KaSyntheticJavaPropertySymbol && site is KtNameReferenceExpression -> calledAccessors(symbol, site)
        symbol is KaSyntheticJavaPropertySymbol -> listOf(symbol.readDeclaration())
        symbol is KaCallableSymbol -> listOf(symbol)
        else -> emptyList()
    }
}

private fun KaCallableSymbol.hasNoSourceOfItsOwn(): Boolean =
    origin == KaSymbolOrigin.INTERSECTION_OVERRIDE ||
        origin == KaSymbolOrigin.SUBSTITUTION_OVERRIDE ||
        origin == KaSymbolOrigin.DELEGATED

/**
 * The nearest declarations that [used] inherits. K2 finds the overridden symbols of a member without a source only for
 * the instance that the scope of its class holds. A call can resolve to another instance, for which each list is empty,
 * so this reads the instance of the scope. A class inherits a declaration in one member only, which identifies it. A
 * member of a local class has a name but no callable ID.
 */
private fun KaSession.inheritedDeclarations(used: KaCallableSymbol): List<KaCallableSymbol> {
    val owner = used.containingDeclaration as? KaClassSymbol
    val name = (used as? KaNamedSymbol)?.name
    if (owner == null || name == null) return emptyList()
    val source = used.fakeOverrideOriginal
    val declared =
        owner.memberScope
            .callables(name)
            .filter { it.fakeOverrideOriginal == source }
            .flatMap { it.allOverriddenSymbols }
            .filterNot { it.hasNoSourceOfItsOwn() }
            .toList()
    val overridden = declared.flatMapTo(mutableSetOf()) { it.allOverriddenSymbols }
    return declared.filterNot { it in overridden }
}

internal fun IntellijK2RelationProjection.confirmMergedMember(
    reference: KtReference,
    subject: RelationEndpoint,
): IntellijReferenceTargetResult =
    when (val use = observation.mergedUse(reference)) {
        MergedUse.Unproven -> IntellijReferenceTargetResult.Unresolved
        is MergedUse.Proven ->
            if (use.declarations.isEmpty()) IntellijReferenceTargetResult.Different
            else confirmCandidates(use.declarations.map(IntellijNamedTarget::Declared), subject)
    }

/** Syntax alone: a type can inherit this member beside another one only if its class can have a subtype. */
internal fun PsiNamedElement.canBeMerged(): Boolean =
    when (this) {
        is KtCallableDeclaration -> !isPrivate() && containingClass()?.canHaveSubtype() == true
        is PsiMember ->
            !hasModifierProperty(PsiModifier.STATIC) &&
                !hasModifierProperty(PsiModifier.PRIVATE) &&
                containingClass?.hasModifierProperty(PsiModifier.FINAL) == false
        else -> false
    }

/** The all-open plugin can open a class without a keyword, so only a kind of class that is always final has none. */
private fun KtClass.canHaveSubtype(): Boolean = !isEnum() && !isInline() && !isAnnotation() && !isData()
