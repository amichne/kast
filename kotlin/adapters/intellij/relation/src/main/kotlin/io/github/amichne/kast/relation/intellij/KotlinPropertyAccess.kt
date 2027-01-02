@file:OptIn(org.jetbrains.kotlin.analysis.api.KaExperimentalApi::class)

package io.github.amichne.kast.relation.intellij

import com.intellij.psi.PsiNamedElement
import io.github.amichne.kast.workspace.intellij.read.IntellijReadObservation
import io.github.amichne.kast.workspace.intellij.read.observedAnalyze
import org.jetbrains.kotlin.analysis.api.KaSession
import org.jetbrains.kotlin.analysis.api.symbols.KaCallableSymbol
import org.jetbrains.kotlin.analysis.api.symbols.KaClassInitializerSymbol
import org.jetbrains.kotlin.analysis.api.symbols.KaClassKind
import org.jetbrains.kotlin.analysis.api.symbols.KaClassSymbol
import org.jetbrains.kotlin.analysis.api.symbols.KaDestructuringDeclarationSymbol
import org.jetbrains.kotlin.analysis.api.symbols.KaKotlinPropertySymbol
import org.jetbrains.kotlin.analysis.api.symbols.KaScriptSymbol
import org.jetbrains.kotlin.analysis.api.symbols.KaSymbolModality
import org.jetbrains.kotlin.analysis.api.symbols.KaTypeAliasSymbol
import org.jetbrains.kotlin.analysis.api.symbols.KaTypeParameterSymbol
import org.jetbrains.kotlin.idea.references.KtReference
import org.jetbrains.kotlin.psi.KtImportDirective
import org.jetbrains.kotlin.psi.KtNameReferenceExpression
import org.jetbrains.kotlin.psi.KtParameter
import org.jetbrains.kotlin.psi.KtProperty
import org.jetbrains.kotlin.psi.psiUtil.getParentOfType

/**
 * Kotlin runs a property's accessor body, delegate or override without a call expression. An access that can run one is
 * a call of the property. An access of a stored final property runs no declared code, so it stays an ordinary use.
 */
internal fun IntellijReadObservation.accessCallsProperty(reference: KtReference, subject: PsiNamedElement): Boolean =
    when (val site = reference.element) {
        is KtNameReferenceExpression ->
            subject.isAccessibleProperty() &&
                site.canNameProperty() &&
                site.getParentOfType<KtImportDirective>(strict = true) == null &&
                observedAnalyze(site) { accessedProperty(reference)?.let { runsCode(it, accessorUse(site)) } == true }
        else -> false
    }

/** The property that one Kotlin name calls in the body of a callee subject; [ConventionCallTarget.NoCall] if none. */
internal fun IntellijK2RelationProjection.resolvePropertyCall(reference: KtReference): ConventionCallTarget {
    val site = reference.element as? KtNameReferenceExpression ?: return ConventionCallTarget.NoCall
    return observation.observedAnalyze(site) {
        when (val property = accessedProperty(reference)) {
            null -> ConventionCallTarget.NoCall
            else -> propertyCall(property, accessorUse(site), observation)
        }
    }
}

internal fun KaSession.propertyCall(
    property: KaKotlinPropertySymbol,
    use: JavaAccessorUse,
    observation: IntellijReadObservation,
): ConventionCallTarget =
    when {
        property.containingModule.isBinary() -> ConventionCallTarget.Binary
        runsCode(property, use) -> ConventionCallTarget.Selected(resolvedSymbolDeclaration(property, observation))
        else -> ConventionCallTarget.NoCall
    }

private fun PsiNamedElement.isAccessibleProperty(): Boolean =
    when (this) {
        is KtProperty -> !isLocal
        is KtParameter -> hasValOrVar()
        else -> false
    }

private fun KaSession.accessedProperty(reference: KtReference): KaKotlinPropertySymbol? =
    reference.resolveToSymbol() as? KaKotlinPropertySymbol

/** The platform declaration supplies the accessor of an `expect` property, so its body is not known here. */
internal fun KaSession.runsCode(property: KaKotlinPropertySymbol, use: JavaAccessorUse): Boolean =
    property.isDelegated ||
        property.isExpect ||
        overridable(property) ||
        when (use) {
            JavaAccessorUse.GETTER -> property.getter?.isNotDefault == true
            JavaAccessorUse.SETTER -> property.setter?.isNotDefault == true
            JavaAccessorUse.GETTER_AND_SETTER ->
                property.getter?.isNotDefault == true || property.setter?.isNotDefault == true
        }

/** An enum entry can override a member of its enum class, although the compiler reports that class as final. */
private fun KaSession.overridable(property: KaKotlinPropertySymbol): Boolean =
    when (val owner = property.containingDeclaration) {
        is KaClassSymbol ->
            property.modality != KaSymbolModality.FINAL &&
                (owner.modality != KaSymbolModality.FINAL || owner.classKind == KaClassKind.ENUM_CLASS)
        null,
        is KaCallableSymbol,
        is KaTypeAliasSymbol,
        is KaTypeParameterSymbol,
        is KaClassInitializerSymbol,
        is KaDestructuringDeclarationSymbol,
        is KaScriptSymbol -> false
    }
