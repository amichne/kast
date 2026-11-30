@file:OptIn(
    org.jetbrains.kotlin.analysis.api.KaExperimentalApi::class,
    org.jetbrains.kotlin.analysis.api.KaIdeApi::class,
)

package io.github.amichne.kast.relation.intellij

import com.intellij.psi.PsiNamedElement
import io.github.amichne.kast.kernel.ReadLimits
import io.github.amichne.kast.relation.contract.RelationLimitation
import io.github.amichne.kast.relation.contract.RelationProviderLocator
import io.github.amichne.kast.relation.contract.RelationProviderState
import io.github.amichne.kast.workspace.intellij.read.IntellijReadObservation
import io.github.amichne.kast.workspace.intellij.read.IntellijReadPhase
import io.github.amichne.kast.workspace.intellij.read.observedAnalyze
import org.jetbrains.kotlin.analysis.api.KaSession
import org.jetbrains.kotlin.analysis.api.projectStructure.kaModule
import org.jetbrains.kotlin.analysis.api.symbols.KaCallableSymbol
import org.jetbrains.kotlin.analysis.api.symbols.KaClassSymbol
import org.jetbrains.kotlin.analysis.api.symbols.KaSymbol
import org.jetbrains.kotlin.analysis.api.symbols.KaSymbolOrigin
import org.jetbrains.kotlin.analysis.api.types.KaClassType

/** K2-owned supers inventory; no index enumeration can manufacture an upward hierarchy edge. */
internal class IntellijSupersInventory(
    private val scope: CompiledRelationScope,
    private val locators: IntellijRelationLocators,
    private val collector: IntellijRelationCollector,
    private val cancellationCheck: () -> Unit,
    private val limits: ReadLimits,
    private val observation: IntellijReadObservation,
) {
    fun prepare(subject: PsiNamedElement): RelationInventoryPreparation {
        observation.phase(IntellijReadPhase.DEFINITION_INVENTORY)
        val inventory = IntellijRelationInventory<RelationProviderLocator.Definition>(collector, limits, observation)
        val declarations =
            observation.observedAnalyze(subject.kaModule(null)) {
                when (val symbol = nativeSymbol(subject)) {
                    is KaCallableSymbol -> sourceDeclarations(symbol.allOverriddenSymbols)
                    is KaClassSymbol -> transitiveSuperclasses(symbol)?.asSequence()?.let(::sourceDeclarations)
                    else -> null
                }
            }
                ?: return unsupported(inventory)
        for (declaration in declarations) {
            if (
                collector.admitProviderCallback(cancellationCheck) !=
                    IntellijRelationProviderEnumerationAdmission.READY
            )
                return inventory.finish(false, RelationProviderState::definitions)
            when (scope.admitSuperProviderSite(declaration.containingFile?.virtualFile)) {
                RelationProviderScopeAdmission.ADMITTED -> {
                    if (collector.admitProviderCandidate() != IntellijRelationProviderEnumerationAdmission.READY)
                        return inventory.finish(false, RelationProviderState::definitions)
                    if (!inventory.append(locators.definition(declaration)))
                        return inventory.finish(false, RelationProviderState::definitions)
                }
                RelationProviderScopeAdmission.SOURCE_DOMAIN_EXCLUDED,
                RelationProviderScopeAdmission.LIBRARY_POLICY_EXCLUDED ->
                    observation.count(io.github.amichne.kast.workspace.intellij.read.IntellijReadCounter.SCOPE_FILTERED)
                RelationProviderScopeAdmission.UNAVAILABLE ->
                    return inventory.finish(false, RelationProviderState::definitions)
            }
        }
        return inventory.finish(true, RelationProviderState::definitions)
    }

    private fun unsupported(
        inventory: IntellijRelationInventory<RelationProviderLocator.Definition>
    ): RelationInventoryPreparation {
        collector.blockPartition(RelationLimitation.UNSUPPORTED_ITEM)
        return inventory.finish(false, RelationProviderState::definitions)
    }
}

private fun KaSession.sourceDeclarations(symbols: Sequence<out KaSymbol>): List<PsiNamedElement>? {
    val declarations = linkedSetOf<PsiNamedElement>()
    for (symbol in symbols) {
        if (symbol.origin == KaSymbolOrigin.LIBRARY || symbol.origin == KaSymbolOrigin.JAVA_LIBRARY) continue
        val declaration = symbol.psi as? PsiNamedElement ?: return null
        declarations += declaration
    }
    return declarations.toList()
}

internal fun KaSession.transitiveSuperclasses(subject: KaClassSymbol): List<KaClassSymbol>? {
    val pending = ArrayDeque<KaClassSymbol>()
    for (type in subject.superTypes) pending += classSymbol(type) ?: return null
    val result = linkedSetOf<KaClassSymbol>()
    while (pending.isNotEmpty()) {
        val current = pending.removeFirst()
        if (current.isKotlinAny() || !result.add(current)) continue
        for (type in current.superTypes) pending += classSymbol(type) ?: return null
    }
    return result.toList()
}

private fun KaSession.classSymbol(type: org.jetbrains.kotlin.analysis.api.types.KaType): KaClassSymbol? =
    (type as? KaClassType)?.symbol as? KaClassSymbol

internal fun KaClassSymbol.isKotlinAny(): Boolean = classId?.asSingleFqName()?.asString() == "kotlin.Any"
