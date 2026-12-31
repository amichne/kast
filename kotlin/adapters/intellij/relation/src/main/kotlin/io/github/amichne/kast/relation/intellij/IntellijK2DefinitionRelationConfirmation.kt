@file:OptIn(
    org.jetbrains.kotlin.analysis.api.KaExperimentalApi::class,
    org.jetbrains.kotlin.analysis.api.KaIdeApi::class,
)

package io.github.amichne.kast.relation.intellij

import com.intellij.psi.PsiClass
import com.intellij.psi.PsiMethod
import com.intellij.psi.PsiNamedElement
import io.github.amichne.kast.kernel.WorkAllowance
import org.jetbrains.kotlin.analysis.api.KaSession
import org.jetbrains.kotlin.analysis.api.symbols.KaCallableSymbol
import org.jetbrains.kotlin.analysis.api.symbols.KaClassSymbol
import org.jetbrains.kotlin.analysis.api.symbols.KaDeclarationSymbol
import org.jetbrains.kotlin.analysis.api.symbols.KaSymbol
import org.jetbrains.kotlin.analysis.api.symbols.KaSymbolModality
import org.jetbrains.kotlin.psi.KtClassOrObject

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
    val throughBody = confirmConstantBody(subject, candidate, relation)
    if (throughBody != null) return throughBody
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

/** The compiler gives no symbol for the body of an enum constant, or for a method that a Java body declares. */
private fun KaSession.confirmConstantBody(
    subject: PsiNamedElement,
    candidate: PsiNamedElement,
    relation: IntellijDefinitionRelation,
): IntellijK2DefinitionConfirmation? =
    when (relation) {
        IntellijDefinitionRelation.INHERITORS -> confirmBodyClass(subject, candidate) { it.isAt(subject) }
        IntellijDefinitionRelation.IMPLEMENTATIONS,
        IntellijDefinitionRelation.RUNNABLE_IMPLEMENTATIONS ->
            candidate.asConstantBodyMethod()?.confirmOverride(subject, OverrideDistance.ANY)
                ?: confirmBodyClass(subject, candidate) { it.isAt(subject) || isSubclass(it, subject) }
        IntellijDefinitionRelation.OVERRIDES ->
            candidate.asConstantBodyMethod()?.confirmOverride(subject, OverrideDistance.DIRECT)
        IntellijDefinitionRelation.SUPERS ->
            subject.asConstantBodyMethod()?.confirmOverride(candidate, OverrideDistance.ANY)
    }

/** The body is a subclass of its enum alone, so each class above the enum is above the body. */
private fun confirmBodyClass(
    subject: PsiNamedElement,
    candidate: PsiNamedElement,
    isBelow: (enum: PsiNamedElement) -> Boolean,
): IntellijK2DefinitionConfirmation? {
    if (!candidate.hasConstantBody() || subject !is PsiClass && subject !is KtClassOrObject) return null
    val enum = candidate.enumOfConstant() ?: return IntellijK2DefinitionConfirmation.UNSUPPORTED
    return if (isBelow(enum)) confirmed() else different()
}

private fun KaSession.isSubclass(enum: PsiNamedElement, subject: PsiNamedElement): Boolean {
    val child = nativeSymbol(enum)
    val parent = nativeSymbol(subject)
    return child is KaClassSymbol && parent is KaClassSymbol && isBelow(child, parent)
}

private fun KaSession.isBelow(child: KaClassSymbol, parent: KaClassSymbol): Boolean {
    if (child.isSubClassOf(parent)) return true
    val seen = linkedSetOf<KaClassSymbol>()
    val pending = ArrayDeque(superclasses(child))
    while (pending.isNotEmpty()) {
        val current = pending.removeFirst()
        if (current.isSameSource(parent)) return true
        if (seen.add(current)) pending += superclasses(current)
    }
    return false
}

private fun KaSession.superclasses(child: KaClassSymbol): List<KaClassSymbol> =
    child.superTypes.mapNotNull(::classSymbol)

/**
 * Whether both symbols are one class in the source. The compiler makes a symbol for each module that compiles a file,
 * and again after the platform reads the file again. Such symbols are not equal, and neither are their PSI elements.
 */
private fun KaClassSymbol.isSameSource(other: KaClassSymbol): Boolean {
    val here = psi
    val there = other.psi
    return classId == other.classId && here != null && there != null && here.isAt(there)
}

private fun PsiMethod.confirmOverride(
    above: PsiNamedElement,
    distance: OverrideDistance,
): IntellijK2DefinitionConfirmation =
    if (overriddenDeclarations(distance).any { it.navigationElement.isAt(above.navigationElement) }) confirmed()
    else different()

private fun KaSession.confirmInheritor(
    parentSymbol: KaSymbol?,
    childSymbol: KaSymbol?,
): IntellijK2DefinitionConfirmation {
    val parent = parentSymbol as? KaClassSymbol ?: return IntellijK2DefinitionConfirmation.UNSUPPORTED
    val child = childSymbol as? KaClassSymbol ?: return IntellijK2DefinitionConfirmation.UNSUPPORTED
    return if (child.isDirectSubClassOf(parent) || superclasses(child).any { it.isSameSource(parent) }) confirmed()
    else different()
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
            if (isBelow(candidate, subject)) confirmed() else different()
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
