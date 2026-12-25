package io.github.amichne.kast.relation.intellij

import com.intellij.psi.PsiElement
import com.intellij.psi.PsiNamedElement
import io.github.amichne.kast.kernel.ReadLimits
import io.github.amichne.kast.relation.contract.RelationProviderLocator
import io.github.amichne.kast.relation.contract.RelationProviderState
import io.github.amichne.kast.workspace.intellij.read.IntellijReadObservation
import io.github.amichne.kast.workspace.intellij.read.IntellijReadPhase

/** Original cross-language definitions provider, normalized once and detached before semantic bounds. */
internal class IntellijDefinitionInventory(
    private val scope: CompiledRelationScope,
    private val locators: IntellijRelationLocators,
    private val collector: IntellijRelationCollector,
    private val cancellationCheck: () -> Unit,
    private val limits: ReadLimits,
    private val observation: IntellijReadObservation,
) {
    /** Each `actual` of an `expect` subject, and the declarations below the subject on every platform. */
    fun prepare(subject: PsiNamedElement, counterparts: SubjectCounterparts): RelationInventoryPreparation {
        observation.phase(IntellijReadPhase.DEFINITION_INVENTORY)
        val inventory = IntellijRelationInventory<RelationProviderLocator.Definition>(collector, limits, observation)
        val admission = NativeRelationScopeAdmission(observation) { collector.admitProviderCallback(cancellationCheck) }
        val actuals =
            when (counterparts) {
                is SubjectCounterparts.Actuals -> counterparts.declarations
                is SubjectCounterparts.Expects,
                is SubjectCounterparts.WrittenAccessor,
                SubjectCounterparts.None -> emptyList()
            }
        val exhausted =
            actuals.all { append(it, inventory) } &&
                (listOf(subject) + counterparts.searched).all { declaration ->
                    observation.forEachDefinition(declaration, scope.nativeScope, admission) { append(it, inventory) }
                }
        return inventory.finish(exhausted, RelationProviderState::definitions)
    }

    private fun append(
        provider: PsiElement,
        inventory: IntellijRelationInventory<RelationProviderLocator.Definition>,
    ): Boolean {
        if (collector.admitProviderCallback(cancellationCheck) != IntellijRelationProviderEnumerationAdmission.READY)
            return false
        return when (scope.admitProviderSite(provider.containingFile?.virtualFile)) {
            RelationProviderScopeAdmission.ADMITTED ->
                collector.admitProviderCandidate() == IntellijRelationProviderEnumerationAdmission.READY &&
                    inventory.append(locators.definition(provider))
            RelationProviderScopeAdmission.SOURCE_DOMAIN_EXCLUDED,
            RelationProviderScopeAdmission.LIBRARY_POLICY_EXCLUDED -> {
                observation.count(io.github.amichne.kast.workspace.intellij.read.IntellijReadCounter.SCOPE_FILTERED)
                true
            }
            RelationProviderScopeAdmission.UNAVAILABLE ->
                collector.blockPartition(
                    io.github.amichne.kast.relation.contract.RelationLimitation.PROVIDER_INCOMPLETE
                )
        }
    }
}
