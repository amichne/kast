@file:OptIn(org.jetbrains.kotlin.analysis.api.KaIdeApi::class)

package io.github.amichne.kast.relation.intellij

import com.intellij.psi.PsiElement
import com.intellij.psi.PsiField
import com.intellij.psi.PsiNamedElement
import io.github.amichne.kast.workspace.intellij.read.IntellijReadObservation
import io.github.amichne.kast.workspace.intellij.read.observedAnalyze
import org.jetbrains.kotlin.analysis.api.KaSession
import org.jetbrains.kotlin.analysis.api.symbols.KaBackingFieldSymbol
import org.jetbrains.kotlin.analysis.api.symbols.KaCallableSymbol
import org.jetbrains.kotlin.analysis.api.symbols.KaContextParameterSymbol
import org.jetbrains.kotlin.analysis.api.symbols.KaEnumEntrySymbol
import org.jetbrains.kotlin.analysis.api.symbols.KaJavaFieldSymbol
import org.jetbrains.kotlin.analysis.api.symbols.KaKotlinPropertySymbol
import org.jetbrains.kotlin.analysis.api.symbols.KaLocalVariableSymbol
import org.jetbrains.kotlin.analysis.api.symbols.KaNamedFunctionSymbol
import org.jetbrains.kotlin.analysis.api.symbols.KaReceiverParameterSymbol
import org.jetbrains.kotlin.analysis.api.symbols.KaSymbol
import org.jetbrains.kotlin.analysis.api.symbols.KaSyntheticJavaPropertySymbol
import org.jetbrains.kotlin.analysis.api.symbols.KaValueParameterSymbol
import org.jetbrains.kotlin.analysis.api.symbols.KaVariableSymbol
import org.jetbrains.kotlin.idea.references.KtReference
import org.jetbrains.kotlin.psi.KtDestructuringDeclarationEntry
import org.jetbrains.kotlin.psi.KtParameter
import org.jetbrains.kotlin.psi.KtProperty

/**
 * Kotlin destructures by position or by name. `(val size) = box` and `(val count = size) = box` read the property
 * `size`, and `[first] = box` calls `component1`. The compiler settings decide what `val (size) = box` does, so only K2
 * separates the two.
 */
internal val KtDestructuringDeclarationEntry.writtenProperty: String?
    get() = initializer?.getReferencedName() ?: name

/** An entry that reads one of [names] of its value, as `(val size) = box` and `(val count = size) = box` do. */
internal data class NamedDestructuring(val names: List<String>) : ConventionSiteSyntax {
    override val spellings: List<String>
        get() = names

    override fun admits(element: PsiElement): Boolean =
        element is KtDestructuringDeclarationEntry && element.writtenProperty in names
}

/** The names by which an entry can read this declaration, or none for a declaration that is no property in Kotlin. */
internal fun PsiNamedElement.destructuredNames(): List<String> =
    when (this) {
        is KtProperty -> if (isLocal) emptyList() else listOfNotNull(name)
        is KtParameter -> if (hasValOrVar()) listOfNotNull(name) else emptyList()
        is PsiField -> listOf(name)
        else -> accessorPropertyNames().map { it.asString() }
    }

/** The property that an entry reads by its name, or null for each other reference. */
internal fun KaSession.destructuredProperty(reference: KtReference): KaVariableSymbol? =
    if (reference.element !is KtDestructuringDeclarationEntry) null
    else reference.resolveToSymbols().filterIsInstance<KaVariableSymbol>().singleOrNull { it !is KaLocalVariableSymbol }

/** The declaration that a read of this property calls: a Java property stands for its getter. */
internal fun KaVariableSymbol.readDeclaration(): KaCallableSymbol =
    if (this is KaSyntheticJavaPropertySymbol) javaGetterSymbol else this

/** Whether K2 proves that this site is an entry that reads a property by its name. */
internal fun PsiElement.readsPropertyByName(observation: IntellijReadObservation): Boolean =
    this is KtDestructuringDeclarationEntry &&
        observation.observedAnalyze(this) {
            conventionReferences().any { destructuredProperty(it) != null }
        }

/** Whether K2 proves that this site is an entry that calls a component function. */
internal fun PsiElement.callsComponent(observation: IntellijReadObservation): Boolean =
    this is KtDestructuringDeclarationEntry &&
        observation.observedAnalyze(this) {
            conventionReferences()
                .flatMap<KtReference, KaSymbol> { it.resolveToSymbols() }
                .any {
                    it is KaNamedFunctionSymbol
                }
        }

/** Whether this site is an entry that reads a stored value by its name. Such a read runs no declared code. */
internal fun PsiElement.readsStoredValueByName(observation: IntellijReadObservation): Boolean =
    this is KtDestructuringDeclarationEntry &&
        observation.observedAnalyze(this) {
            conventionReferences().any { reference ->
                when (val property = destructuredProperty(reference)) {
                    null,
                    is KaSyntheticJavaPropertySymbol -> false
                    is KaKotlinPropertySymbol -> !runsCode(property, JavaAccessorUse.GETTER)
                    is KaBackingFieldSymbol,
                    is KaEnumEntrySymbol,
                    is KaJavaFieldSymbol,
                    is KaLocalVariableSymbol,
                    is KaContextParameterSymbol,
                    is KaReceiverParameterSymbol,
                    is KaValueParameterSymbol -> true
                }
            }
        }

/** What an entry of a callee subject calls. An entry that reads no property by name calls a component function. */
internal fun IntellijK2RelationProjection.resolveDestructuring(reference: KtReference): ConventionCallTarget =
    observation.observedAnalyze(reference.element) {
        when (val property = destructuredProperty(reference)) {
            null -> null
            is KaSyntheticJavaPropertySymbol ->
                selectedConvention(property.javaGetterSymbol, ConventionCallRole.COMPONENT, observation)
            is KaKotlinPropertySymbol -> propertyCall(property, JavaAccessorUse.GETTER, observation)
            is KaBackingFieldSymbol,
            is KaEnumEntrySymbol,
            is KaJavaFieldSymbol,
            is KaLocalVariableSymbol,
            is KaContextParameterSymbol,
            is KaReceiverParameterSymbol,
            is KaValueParameterSymbol -> ConventionCallTarget.NoCall
        }
    } ?: resolveConventionFunction(reference, ConventionCallRole.COMPONENT)
