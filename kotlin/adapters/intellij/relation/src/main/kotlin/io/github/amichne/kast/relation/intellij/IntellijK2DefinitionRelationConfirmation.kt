@file:OptIn(
    org.jetbrains.kotlin.analysis.api.KaExperimentalApi::class,
    org.jetbrains.kotlin.analysis.api.KaIdeApi::class,
)

package io.github.amichne.kast.relation.intellij

import com.intellij.psi.PsiNamedElement
import io.github.amichne.kast.kernel.WorkAllowance
import org.jetbrains.kotlin.analysis.api.KaSession
import org.jetbrains.kotlin.analysis.api.symbols.KaCallableSymbol
import org.jetbrains.kotlin.analysis.api.symbols.KaClassSymbol
import org.jetbrains.kotlin.analysis.api.symbols.KaDeclarationSymbol
import org.jetbrains.kotlin.analysis.api.symbols.KaSymbol
import org.jetbrains.kotlin.analysis.api.symbols.KaSymbolModality

/**
 * Confirms one closed definition meaning between a subject and a candidate inside one K2 session. Index enumeration
 * alone never admits a definition edge; each meaning reads its own K2 relation API.
 */
internal fun KaSession.confirmDefinitionInSession(
    subject: PsiNamedElement,
    candidate: PsiNamedElement,
    relation: IntellijDefinitionRelation,
    workAllowance: WorkAllowance,
): IntellijK2DefinitionConfirmation {
    // The derived side sees each declaration above it, so one that it cannot see is not above it.
    if (!subject.canBeAnalysed() || !candidate.canBeAnalysed()) return different()
    val subjectSymbol = nativeSymbol(subject)
    val candidateSymbol = nativeSymbol(candidate)
    return when (relation) {
        IntellijDefinitionRelation.INHERITORS -> confirmInheritor(subjectSymbol, candidateSymbol)
        IntellijDefinitionRelation.OVERRIDES -> confirmOverride(subjectSymbol, candidateSymbol, workAllowance)
        IntellijDefinitionRelation.IMPLEMENTATIONS ->
            confirmImplementation(subjectSymbol, candidateSymbol, workAllowance)
        IntellijDefinitionRelation.RUNNABLE_IMPLEMENTATIONS ->
            confirmRunnable(subjectSymbol, candidateSymbol, workAllowance)
        IntellijDefinitionRelation.SUPERS -> confirmSuper(subjectSymbol, candidateSymbol, workAllowance)
    }
}

private fun KaSession.confirmInheritor(
    parentSymbol: KaSymbol?,
    childSymbol: KaSymbol?,
): IntellijK2DefinitionConfirmation {
    val parent = parentSymbol as? KaClassSymbol ?: return IntellijK2DefinitionConfirmation.UNSUPPORTED
    val child = childSymbol as? KaClassSymbol ?: return IntellijK2DefinitionConfirmation.UNSUPPORTED
    return if (child.isDirectSubClassOf(parent)) confirmed() else different()
}

private fun KaSession.confirmOverride(
    parentSymbol: KaSymbol?,
    childSymbol: KaSymbol?,
    workAllowance: WorkAllowance,
): IntellijK2DefinitionConfirmation {
    val parent = parentSymbol as? KaCallableSymbol ?: return IntellijK2DefinitionConfirmation.UNSUPPORTED
    val child = childSymbol as? KaCallableSymbol ?: return IntellijK2DefinitionConfirmation.UNSUPPORTED
    return if (
        child.directlyOverriddenSymbols.any {
            it.compareIdentity(parent, this, workAllowance) == IntellijSymbolIdentityComparison.SAME
        }
    )
        confirmed()
    else different()
}

private fun KaSession.confirmRunnable(
    subject: KaSymbol?,
    candidate: KaSymbol?,
    workAllowance: WorkAllowance,
): IntellijK2DefinitionConfirmation {
    val modality = (candidate as? KaDeclarationSymbol)?.modality
    return if (modality == KaSymbolModality.ABSTRACT) different()
    else confirmImplementation(subject, candidate, workAllowance)
}

private fun KaSession.confirmImplementation(
    subject: KaSymbol?,
    candidate: KaSymbol?,
    workAllowance: WorkAllowance,
): IntellijK2DefinitionConfirmation =
    when {
        subject is KaClassSymbol && candidate is KaClassSymbol ->
            if (candidate.isSubClassOf(subject)) confirmed() else different()
        subject is KaCallableSymbol && candidate is KaCallableSymbol ->
            if (
                candidate.allOverriddenSymbols.any {
                    it.compareIdentity(subject, this, workAllowance) == IntellijSymbolIdentityComparison.SAME
                }
            )
                confirmed()
            else different()
        else -> IntellijK2DefinitionConfirmation.UNSUPPORTED
    }

private fun KaSession.confirmSuper(
    subject: KaSymbol?,
    candidate: KaSymbol?,
    workAllowance: WorkAllowance,
): IntellijK2DefinitionConfirmation =
    when {
        subject is KaCallableSymbol && candidate is KaCallableSymbol ->
            if (
                subject.allOverriddenSymbols.any {
                    it.compareIdentity(candidate, this, workAllowance) == IntellijSymbolIdentityComparison.SAME
                }
            )
                confirmed()
            else different()
        subject is KaClassSymbol && candidate is KaClassSymbol ->
            if (
                transitiveSuperclasses(subject)?.any {
                    it.compareIdentity(candidate, this, workAllowance) == IntellijSymbolIdentityComparison.SAME
                } == true
            )
                confirmed()
            else different()
        else -> IntellijK2DefinitionConfirmation.UNSUPPORTED
    }

private fun confirmed() = IntellijK2DefinitionConfirmation.CONFIRMED

private fun different() = IntellijK2DefinitionConfirmation.DIFFERENT_RELATION
