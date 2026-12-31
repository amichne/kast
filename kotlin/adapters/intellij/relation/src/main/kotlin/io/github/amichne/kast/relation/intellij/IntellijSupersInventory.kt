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
import org.jetbrains.kotlin.analysis.api.types.KaClassType

private enum class SupersEnumerationStep {
    CONTINUE,
    STOP,
}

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
            subject.asConstantBodyMethod()?.overriddenDeclarations(OverrideDistance.ANY)
                ?: observation.observedAnalyze(subject.kaModule(null)) {
                    when (val symbol = nativeSymbol(subject)) {
                        is KaCallableSymbol -> namedDeclarations(symbol.allOverriddenSymbols)
                        is KaClassSymbol -> transitiveSuperclasses(symbol)?.asSequence()?.let(::namedDeclarations)
                        else -> null
                    }
                }
                ?: return unsupported(inventory)
        for (declaration in declarations) {
            when (enumerate(declaration, inventory)) {
                SupersEnumerationStep.CONTINUE -> Unit
                SupersEnumerationStep.STOP -> return inventory.finish(false, RelationProviderState::definitions)
            }
        }
        return inventory.finish(true, RelationProviderState::definitions)
    }

    /**
     * Admits one super under the destination scope. A source exclusion is counted. A library declaration is admitted,
     * so that the read can name it as evidence. Every other refusal stops.
     */
    private fun enumerate(
        declaration: PsiNamedElement,
        inventory: IntellijRelationInventory<RelationProviderLocator.Definition>,
    ): SupersEnumerationStep {
        if (collector.admitProviderCallback(cancellationCheck) != IntellijRelationProviderEnumerationAdmission.READY)
            return SupersEnumerationStep.STOP
        return when (scope.admitSuperProviderSite(declaration.containingFile?.virtualFile)) {
            RelationProviderScopeAdmission.ADMITTED,
            RelationProviderScopeAdmission.LIBRARY_POLICY_EXCLUDED ->
                if (
                    collector.admitProviderCandidate() == IntellijRelationProviderEnumerationAdmission.READY &&
                        inventory.append(locators.definition(declaration))
                )
                    SupersEnumerationStep.CONTINUE
                else SupersEnumerationStep.STOP
            RelationProviderScopeAdmission.SOURCE_DOMAIN_EXCLUDED -> {
                observation.count(io.github.amichne.kast.workspace.intellij.read.IntellijReadCounter.SCOPE_FILTERED)
                SupersEnumerationStep.CONTINUE
            }
            RelationProviderScopeAdmission.UNAVAILABLE -> SupersEnumerationStep.STOP
        }
    }

    private fun unsupported(
        inventory: IntellijRelationInventory<RelationProviderLocator.Definition>
    ): RelationInventoryPreparation {
        val _ = collector.blockPartition(RelationLimitation.UNSUPPORTED_ITEM)
        return inventory.finish(false, RelationProviderState::definitions)
    }
}

private fun KaSession.namedDeclarations(symbols: Sequence<out KaSymbol>): List<PsiNamedElement>? {
    val declarations = linkedSetOf<PsiNamedElement>()
    for (symbol in symbols) {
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

internal fun KaSession.classSymbol(type: org.jetbrains.kotlin.analysis.api.types.KaType): KaClassSymbol? =
    (type as? KaClassType)?.symbol as? KaClassSymbol

internal fun KaClassSymbol.isKotlinAny(): Boolean = classId?.asSingleFqName()?.asString() == "kotlin.Any"
