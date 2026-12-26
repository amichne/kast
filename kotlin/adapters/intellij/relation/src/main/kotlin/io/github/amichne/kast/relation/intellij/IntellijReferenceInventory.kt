package io.github.amichne.kast.relation.intellij

import com.intellij.psi.PsiNamedElement
import com.intellij.psi.PsiReference
import io.github.amichne.kast.kernel.ReadLimits
import io.github.amichne.kast.relation.contract.RelationLimitation
import io.github.amichne.kast.relation.contract.RelationMeaning
import io.github.amichne.kast.relation.contract.RelationProviderLocator
import io.github.amichne.kast.relation.contract.RelationProviderState
import io.github.amichne.kast.workspace.intellij.read.IntellijReadCounter
import io.github.amichne.kast.workspace.intellij.read.IntellijReadObservation
import io.github.amichne.kast.workspace.intellij.read.IntellijReadPhase
import org.jetbrains.kotlin.idea.references.mainReference
import org.jetbrains.kotlin.psi.KtNameReferenceExpression

/**
 * Native reference search supplemented by property syntax, companion aliases, constructor delegation calls,
 * constructions through a typealias or an import alias, unresolved Java and Kotlin uses and Kast's own convention
 * sites. Only detached locators survive preparation. Each candidate still needs exact compiler confirmation.
 */
internal class IntellijReferenceInventory(
    private val scope: CompiledRelationScope,
    private val locators: IntellijRelationLocators,
    private val collector: IntellijRelationCollector,
    private val cancellationCheck: () -> Unit,
    private val limits: ReadLimits,
    private val observation: IntellijReadObservation,
    private val kotlinUses: KotlinUnresolvedUses = KotlinUnresolvedUses.None,
    private val conventionSites: ConventionSiteSearch = ConventionSiteSearch.None,
    private val admitsReference: (PsiReference) -> Boolean = { true },
) {
    /** The uses of [subject] and of each declaration that stands for it on another platform. */
    fun prepare(subject: PsiNamedElement, counterparts: SubjectCounterparts): RelationInventoryPreparation {
        observation.phase(referenceInventoryPhase(scope.request.meaning))
        val inventory = IntellijRelationInventory<RelationProviderLocator.Reference>(collector, limits, observation)
        val admission = NativeRelationScopeAdmission(observation) { collector.admitProviderCallback(cancellationCheck) }
        val exhausted =
            (listOf(subject) + counterparts.searched).all { appendUses(it, admission, inventory) } &&
                kotlinUses.forEach(admission, collector, observation) { append(it, inventory) } &&
                conventionSites.forEachSite(admission, collector, observation) { append(it, inventory) }
        return inventory.finish(exhausted, RelationProviderState::references)
    }

    private fun appendUses(
        subject: PsiNamedElement,
        admission: NativeRelationScopeAdmission,
        inventory: IntellijRelationInventory<RelationProviderLocator.Reference>,
    ): Boolean {
        val aliases = AliasedCompanionUses(locators.projection, scope.request.meaning, subject)
        val delegations = ConstructorDelegationCalls(subject, scope.request.meaning)
        val typeAliases = TypeAliasConstructionUses(subject, scope.request.meaning)
        val importAliases = ImportAliasConstructionUses(subject, scope.request.meaning)
        val javaUses = JavaUnsearchedUses(subject, scope.request.meaning)
        return observation.forEachReference(
            subject = subject,
            scope = scope.nativeScope,
            admission = admission,
            conventions = NativeConventionSearch.NAMED_USES_ONLY,
        ) { reference ->
            if (delegations.replaces(reference)) return@forEachReference true
            aliases.observe(reference)
            kotlinUses.observe(reference)
            conventionSites.observe(reference)
            delegations.observe(reference)
            typeAliases.observe(reference)
            importAliases.observe(reference)
            javaUses.observe(reference)
            append(reference, inventory)
        } &&
            appendPropertyUses(subject, admission, inventory) &&
            aliases.sites().all { append(it, inventory) } &&
            typeAliases.forEach(observation, scope.nativeScope, admission) { reference ->
                delegations.observe(reference)
                importAliases.observe(reference)
                append(reference, inventory)
            } &&
            importAliases.forEach(observation, scope.nativeScope, admission) { reference ->
                delegations.observe(reference)
                append(reference, inventory)
            } &&
            delegations.forEach(observation, scope.nativeScope, admission, collector::blockPartition) {
                append(it, inventory)
            } &&
            javaUses.forEach(
                observation = observation,
                scope = scope.nativeScope,
                admission = admission,
                collector = collector,
            ) {
                append(it, inventory)
            }
    }

    /**
     * Native reference search lists a property use only when its name equals the accessor's, as for `isActive`. K2
     * resolves every Kotlin name with a property name of [subject]. A name that selects an accessor with the subject's
     * name, or that K2 cannot resolve, enters the inventory; confirmation then proves its exact target. A name that K2
     * resolves to any other declaration spends no candidate capacity.
     */
    private fun appendPropertyUses(
        subject: PsiNamedElement,
        admission: NativeRelationScopeAdmission,
        inventory: IntellijRelationInventory<RelationProviderLocator.Reference>,
    ): Boolean {
        if (scope.request.meaning == RelationMeaning.TypeUses) return true
        val projection = locators.projection
        return projection.javaPropertyNames(subject).all { name ->
            val query =
                KotlinNameSearch(
                    name = name,
                    scope = scope.nativeScope,
                    eligible = { it is KtNameReferenceExpression && it.canUsePropertySyntax() },
                )
            observation.forEachKotlinName(locators.project, query, admission) { site ->
                when (
                    val property =
                        (site as? KtNameReferenceExpression)?.let(projection::javaPropertySite)
                            ?: JavaPropertySite.NotJavaProperty
                ) {
                    is JavaPropertySite.Accessed ->
                        property.accessors.none { it.asString() == subject.name } ||
                            append(site.mainReference, inventory)
                    JavaPropertySite.Unresolved -> append(site.mainReference, inventory)
                    JavaPropertySite.NotJavaProperty -> true
                }
            }
        }
    }

    private fun append(
        reference: PsiReference,
        inventory: IntellijRelationInventory<RelationProviderLocator.Reference>,
    ): Boolean {
        if (collector.admitProviderCallback(cancellationCheck) != IntellijRelationProviderEnumerationAdmission.READY)
            return false
        return when (scope.admitProviderSite(reference.element.containingFile?.virtualFile)) {
            RelationProviderScopeAdmission.ADMITTED ->
                if (admitsReference(reference))
                    collector.admitProviderCandidate() == IntellijRelationProviderEnumerationAdmission.READY &&
                        inventory.append(locators.reference(reference))
                else {
                    observation.count(IntellijReadCounter.SCOPE_FILTERED)
                    true
                }
            RelationProviderScopeAdmission.SOURCE_DOMAIN_EXCLUDED,
            RelationProviderScopeAdmission.LIBRARY_POLICY_EXCLUDED -> {
                observation.count(IntellijReadCounter.SCOPE_FILTERED)
                true
            }
            RelationProviderScopeAdmission.UNAVAILABLE ->
                collector.blockPartition(RelationLimitation.PROVIDER_INCOMPLETE)
        }
    }
}

internal fun referenceInventoryPhase(meaning: RelationMeaning): IntellijReadPhase =
    when (meaning) {
        RelationMeaning.References -> IntellijReadPhase.REFERENCE_INVENTORY
        RelationMeaning.Callers -> IntellijReadPhase.CALLER_REFERENCE_INVENTORY
        RelationMeaning.TypeUses -> IntellijReadPhase.TYPE_USE_REFERENCE_INVENTORY
        else -> error("Only reference-backed relation plans enter reference inventory")
    }
