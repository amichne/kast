package io.github.amichne.kast.relation.intellij

import com.intellij.openapi.project.Project
import com.intellij.psi.PsiMethod
import com.intellij.psi.PsiNamedElement
import com.intellij.psi.PsiRecordComponent
import io.github.amichne.kast.relation.contract.ConventionSearchGap
import io.github.amichne.kast.workspace.intellij.read.IntellijReadObservation
import io.github.amichne.kast.workspace.intellij.read.isBinaryDeclaration
import io.github.amichne.kast.workspace.intellij.read.observedAnalyze
import org.jetbrains.kotlin.analysis.api.KaSession
import org.jetbrains.kotlin.analysis.api.symbols.KaAnonymousFunctionSymbol
import org.jetbrains.kotlin.analysis.api.symbols.KaConstructorSymbol
import org.jetbrains.kotlin.analysis.api.symbols.KaNamedClassSymbol
import org.jetbrains.kotlin.analysis.api.symbols.KaNamedFunctionSymbol
import org.jetbrains.kotlin.analysis.api.symbols.KaPropertyGetterSymbol
import org.jetbrains.kotlin.analysis.api.symbols.KaPropertySetterSymbol
import org.jetbrains.kotlin.analysis.api.symbols.KaSamConstructorSymbol
import org.jetbrains.kotlin.analysis.api.symbols.KaSymbolModality
import org.jetbrains.kotlin.analysis.api.symbols.KaSymbolVisibility
import org.jetbrains.kotlin.psi.KtClass
import org.jetbrains.kotlin.psi.KtNamedFunction
import org.jetbrains.kotlin.psi.KtParameter
import org.jetbrains.kotlin.psi.KtPrimaryConstructor
import org.jetbrains.kotlin.psi.KtProperty
import org.jetbrains.kotlin.psi.psiUtil.containingClassOrObject

/**
 * How a read finds the uses that do not name the subject, such as `a + b` for `plus`.
 *
 * Kast reads each element of the subject's call syntax in the searched modules that can see the subject. The work has a
 * known limit, the number of those elements, and the result does not depend on how a search follows types. Native
 * operator search follows the receiver type from declaration to declaration without a limit, so no read uses it.
 */
internal sealed interface ConventionSearchCoverage {
    /**
     * The name search holds every use, except in the syntax that [ConventionSiteSyntax.unreported] gives and that each
     * read adds.
     */
    data object NamedUses : ConventionSearchCoverage

    /** Elements of [syntax] can also call the subject. Their inventory is exhaustive by construction. */
    data class Inventoried(val syntax: ConventionSiteSyntax) : ConventionSearchCoverage

    /** The inventory confirms sites of a source subject only, so a compiled declaration keeps [gap]. */
    data class Incomplete(val gap: ConventionSearchGap) : ConventionSearchCoverage
}

/**
 * The reference inventory enumerates the Kotlin property uses of a Java accessor itself, so property syntax needs no
 * inventory here.
 */
internal fun IntellijK2RelationProjection.conventionSearchCoverage(subject: PsiNamedElement): ConventionSearchCoverage =
    when (subject) {
        // Kotlin accepts a matching Java method as an operator without a modifier.
        is PsiRecordComponent,
        is PsiMethod -> subject.operatorCoverage(subject.conventionSyntax() != null)
        is KtNamedFunction -> subject.operatorCoverage(isConventionSubject(subject))
        // A data class property is also the target of its generated component function.
        is KtParameter -> subject.inventoried()
        // Decompiled source lists that property in the class body.
        is KtProperty ->
            if (subject.isBinaryDeclaration() && subject.isDataProperty()) COMPILED_DECLARATION
            else ConventionSearchCoverage.NamedUses
        else -> ConventionSearchCoverage.NamedUses
    }

/**
 * The elements of [syntax] in [searched] that can call [subject]. A plain function call is the only frequent element
 * that no convention can call, so K2 removes it before it enters the inventory. K2 also gives each destructuring entry
 * to the syntax that it proves, so two searches of one subject never read the same entry.
 */
internal fun IntellijReadObservation.conventionSiteInventory(
    project: Project,
    subject: PsiNamedElement,
    syntax: ConventionSiteSyntax,
    searched: CompiledRelationScope,
): ConventionSiteSearch {
    val everywhere =
        ConventionSiteSearch.Inventory(project, syntax, conventionSiteScope(project, subject, searched)) { site ->
            when (syntax) {
                ConventionSiteSyntax.Invocation -> site.canCallInvoke(this)
                is ConventionSiteSyntax.Destructuring -> !site.readsPropertyByName(this)
                is NamedDestructuring -> !site.callsComponent(this)
                is ConventionSiteSyntax.Operation,
                ConventionSiteSyntax.IndexedRead,
                ConventionSiteSyntax.IndexedWrite,
                ConventionSiteSyntax.Loop,
                is ConventionSiteSyntax.Delegate,
                WhenEquality,
                CollectionLiteral,
                is ConventionSiteSyntax.JavaStatement,
                is RecordPattern -> true
            }
        }
    if (syntax != ConventionSiteSyntax.Invocation) return everywhere
    return when (val owner = InvokeOwner.of(subject)) {
        InvokeOwner.Other -> everywhere
        is InvokeOwner.Singleton -> ObjectInvocationSearch(owner.invoked, everywhere)
    }
}

private fun PsiNamedElement.operatorCoverage(isOperator: Boolean): ConventionSearchCoverage =
    when {
        !isOperator -> ConventionSearchCoverage.NamedUses
        isBinaryDeclaration() -> COMPILED_DECLARATION
        else -> inventoried()
    }

private fun PsiNamedElement.inventoried(): ConventionSearchCoverage =
    conventionSyntax()?.let(ConventionSearchCoverage::Inventoried) ?: ConventionSearchCoverage.NamedUses

internal fun KtParameter.componentPosition(): Int? =
    (ownerFunction as? KtPrimaryConstructor)?.valueParameters?.indexOf(this)?.takeIf { it >= 0 }

private val COMPILED_DECLARATION = ConventionSearchCoverage.Incomplete(ConventionSearchGap.CompiledDeclaration)

private fun IntellijK2RelationProjection.isConventionSubject(function: KtNamedFunction): Boolean =
    observation.observedAnalyze(function) {
        when (val symbol = function.symbol) {
            is KaNamedFunctionSymbol ->
                symbol.isOperator ||
                    symbol.allOverriddenSymbols.any { (it as? KaNamedFunctionSymbol)?.isOperator == true } ||
                    function.conventionSyntax() != null && canJoinOperator(symbol)
            is KaAnonymousFunctionSymbol,
            is KaConstructorSymbol,
            is KaPropertyGetterSymbol,
            is KaPropertySetterSymbol,
            is KaSamConstructorSymbol -> false
        }
    }

/**
 * A type can inherit this function beside an operator function of the same signature. The compiler merges the two, so
 * an operator on that type calls this function although it has no `operator` modifier.
 */
private fun KaSession.canJoinOperator(function: KaNamedFunctionSymbol): Boolean {
    val owner = function.containingDeclaration as? KaNamedClassSymbol
    return owner != null &&
        owner.modality != KaSymbolModality.FINAL &&
        function.visibility != KaSymbolVisibility.PRIVATE
}

internal fun KtParameter.isDataComponent(): Boolean =
    hasValOrVar() &&
        ((ownerFunction as? KtPrimaryConstructor)?.getContainingClassOrObject() as? KtClass)?.isData() == true

private fun KtProperty.isDataProperty(): Boolean {
    val owner = containingClassOrObject as? KtClass ?: return false
    return owner.isData() && owner.primaryConstructorParameters.any { it.name == name }
}
