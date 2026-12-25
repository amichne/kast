package io.github.amichne.kast.relation.intellij

import com.intellij.openapi.project.Project
import com.intellij.psi.PsiNamedElement
import com.intellij.psi.PsiReference
import io.github.amichne.kast.kernel.ReadLimits
import io.github.amichne.kast.kernel.Refinement
import io.github.amichne.kast.relation.contract.RelationLimitation
import io.github.amichne.kast.relation.contract.RelationMeaning
import io.github.amichne.kast.relation.contract.RelationOccurrence
import io.github.amichne.kast.relation.contract.RelationOmissionSample
import io.github.amichne.kast.relation.contract.RelationProviderLocator
import io.github.amichne.kast.relation.contract.RelationProviderPosition
import io.github.amichne.kast.relation.contract.RelationProviderState
import io.github.amichne.kast.relation.contract.RelationReadPosition
import io.github.amichne.kast.relation.contract.RelationRequest
import io.github.amichne.kast.workspace.intellij.read.IntellijReadContributor
import io.github.amichne.kast.workspace.intellij.read.IntellijReadCounter
import io.github.amichne.kast.workspace.intellij.read.IntellijReadGauge
import io.github.amichne.kast.workspace.intellij.read.IntellijReadGaugeValue
import io.github.amichne.kast.workspace.intellij.read.IntellijReadObservation
import io.github.amichne.kast.workspace.intellij.read.IntellijReadPhase

/** One ordinal consumption protocol for all original native relation inventories. */
internal class IntellijRetainedRelationRead(
    project: Project,
    private val scope: CompiledRelationScope,
    private val projection: IntellijK2RelationProjection,
    private val limits: ReadLimits,
    private val observation: IntellijReadObservation,
    private val cancellationCheck: () -> Unit,
    private val inventories: IntellijReferenceInventoryReuse = IntellijReferenceInventoryReuse.Disabled,
    private val kotlinUses: KotlinUnresolvedUses = KotlinUnresolvedUses.None,
    private val conventionSites: ConventionSiteSearch = ConventionSiteSearch.None,
    private val admitsReference: (PsiReference) -> Boolean = { true },
) {
    private val locators = IntellijRelationLocators(project, scope, projection, cancellationCheck, observation)

    fun references(
        request: RelationRequest,
        subject: PsiNamedElement,
        collector: IntellijRelationCollector,
        process: (PsiReference) -> Boolean,
        termination: (ProviderTermination) -> IntellijRelationTermination,
        counterparts: SubjectCounterparts = SubjectCounterparts.None,
    ): IntellijRelationTermination =
        termination(
            readRelationInventory(
                request,
                collector,
                {
                    IntellijReferenceInventory(
                            scope,
                            locators,
                            collector,
                            cancellationCheck,
                            limits,
                            observation,
                            kotlinUses,
                            conventionSites,
                            admitsReference,
                        )
                        .prepare(subject, counterparts)
                },
                { state, locator ->
                    observation.phase(IntellijReadPhase.REFERENCE_CONFIRMATION)
                    when (locator) {
                        is RelationProviderLocator.Reference ->
                            if (state.alreadyConfirmed(locator)) collector.dismissProviderItem()
                            else
                                confirm(request, state, locators.restoreReference(locator), locator, collector, process)
                        else -> collector.blockPartition(RelationLimitation.PROVIDER_INCOMPLETE)
                    }
                },
                cancellationCheck,
                observation,
                inventories = inventories,
            )
        )

    fun definitions(
        request: RelationRequest,
        subject: PsiNamedElement,
        collector: IntellijRelationCollector,
        process: (IntellijRestoredDefinition) -> Boolean,
        termination: (ProviderTermination) -> IntellijRelationTermination,
        counterparts: SubjectCounterparts = SubjectCounterparts.None,
    ): IntellijRelationTermination =
        termination(
            readRelationInventory(
                request,
                collector,
                {
                    IntellijDefinitionInventory(scope, locators, collector, cancellationCheck, limits, observation)
                        .prepare(subject, counterparts)
                },
                { state, locator ->
                    observation.phase(IntellijReadPhase.DEFINITION_CONFIRMATION)
                    when (locator) {
                        is RelationProviderLocator.Definition ->
                            confirm(request, state, locators.restoreDefinition(locator), locator, collector, process)
                        else -> collector.blockPartition(RelationLimitation.PROVIDER_INCOMPLETE)
                    }
                },
                cancellationCheck,
                observation,
            )
        )

    fun supers(
        request: RelationRequest,
        subject: PsiNamedElement,
        collector: IntellijRelationCollector,
        process: (IntellijRestoredDefinition) -> Boolean,
        termination: (ProviderTermination) -> IntellijRelationTermination,
    ): IntellijRelationTermination =
        termination(
            readRelationInventory(
                request,
                collector,
                {
                    IntellijSupersInventory(scope, locators, collector, cancellationCheck, limits, observation)
                        .prepare(subject)
                },
                { state, locator ->
                    observation.phase(IntellijReadPhase.DEFINITION_CONFIRMATION)
                    when (locator) {
                        is RelationProviderLocator.Definition ->
                            confirm(request, state, locators.restoreDefinition(locator), locator, collector, process)
                        else -> collector.blockPartition(RelationLimitation.PROVIDER_INCOMPLETE)
                    }
                },
                cancellationCheck,
                observation,
            )
        )

    fun callees(
        request: RelationRequest,
        subject: IntellijRelationSubjectLookup.Found,
        collector: IntellijRelationCollector,
        process: (CalleeProviderItem) -> Boolean,
        termination: (ProviderTermination) -> IntellijRelationTermination,
    ): IntellijRelationTermination =
        termination(
            readRelationInventory(
                request,
                collector,
                {
                    IntellijCalleeInventory(locators, projection, collector, cancellationCheck, limits, observation)
                        .prepare(subject.declaration)
                },
                { state, locator ->
                    observation.phase(IntellijReadPhase.CALLEE_CONFIRMATION)
                    when (locator) {
                        is RelationProviderLocator.Callee ->
                            confirm(
                                request,
                                state,
                                locators.restoreCallee(locator, subject),
                                locator,
                                collector,
                                process,
                            )
                        else -> collector.blockPartition(RelationLimitation.PROVIDER_INCOMPLETE)
                    }
                },
                cancellationCheck,
                observation,
            )
        )

    private fun <Value> confirm(
        request: RelationRequest,
        state: RelationProviderState,
        restored: Refinement<Value, RelationLimitation>,
        locator: RelationProviderLocator,
        collector: IntellijRelationCollector,
        process: (Value) -> Boolean,
    ): Boolean =
        when (restored) {
            is Refinement.Refined -> {
                observeRelationLocatorRestoration(request, state.consumedLocatorCount, observation)
                process(restored.value)
            }
            is Refinement.Rejected ->
                when (
                    val occurrence =
                        RelationOccurrence.fromBoundary(
                            locator.file,
                            locator.range.startInclusive,
                            locator.range.endExclusive,
                        )
                ) {
                    is Refinement.Refined ->
                        collector.examineIncomplete(restored.failure, RelationOmissionSample.Located(occurrence.value))
                    is Refinement.Rejected -> collector.blockPartition(RelationLimitation.PROVIDER_INCOMPLETE)
                }
        }
}

/** Native preparation and confirmation are explicit effects; successors consume only retained unfinished locators. */
internal fun readRelationInventory(
    request: RelationRequest,
    collector: IntellijRelationCollector,
    prepare: () -> RelationInventoryPreparation,
    confirm: (RelationProviderState, RelationProviderLocator) -> Boolean,
    cancellationCheck: () -> Unit,
    observation: IntellijReadObservation = IntellijReadObservation.None,
    clockNanoseconds: () -> Long = System::nanoTime,
    inventories: IntellijReferenceInventoryReuse = IntellijReferenceInventoryReuse.Disabled,
): ProviderTermination {
    var retained =
        when (
            val inventory =
                request.inventoryForInvocation(collector, prepare, observation, clockNanoseconds, inventories)
        ) {
            is RelationInventoryPreparation.Prepared -> inventory.state
            RelationInventoryPreparation.Unavailable -> return ProviderTermination.HALTED
        }
    val confirmationStarted = clockNanoseconds()
    try {
        observation.count(IntellijReadCounter.RELATION_REPLAYED_PREFIX, amount = 0)
        while (retained.hasUnfinishedWork) {
            cancellationCheck()
            val locator = retained.prepared.first()
            if (collector.beginProviderItem(locator.descriptor) != IntellijRelationProviderItemAdmission.READY)
                return ProviderTermination.HALTED
            when (val consumed = consumeRelationLocator(retained, locator, collector, confirm)) {
                is RelationLocatorConsumption.Continue -> retained = consumed.state
                RelationLocatorConsumption.Halted -> return ProviderTermination.HALTED
            }
        }
        return ProviderTermination.TERMINAL
    } finally {
        observeRelationElapsed(
            IntellijReadGauge.RELATION_CONFIRMATION_NANOS,
            confirmationStarted,
            clockNanoseconds,
            observation,
        )
    }
}

private fun RelationRequest.inventoryForInvocation(
    collector: IntellijRelationCollector,
    prepare: () -> RelationInventoryPreparation,
    observation: IntellijReadObservation,
    clockNanoseconds: () -> Long,
    inventories: IntellijReferenceInventoryReuse,
): RelationInventoryPreparation {
    collector.observeInventoryAllowance()
    if (collector.admitProviderEnumeration() != IntellijRelationProviderEnumerationAdmission.READY) {
        observation.count(IntellijReadCounter.RELATION_INVENTORY_UNAVAILABLE)
        return RelationInventoryPreparation.Unavailable
    }
    return when (val selected = position) {
        RelationReadPosition.Start -> prepareInventory(collector, prepare, observation, clockNanoseconds, inventories)
        is RelationReadPosition.Resume -> RelationInventoryPreparation.Prepared(selected.continuation.providerState)
    }.also { prepared ->
        when (prepared) {
            is RelationInventoryPreparation.Prepared -> Unit
            RelationInventoryPreparation.Unavailable ->
                observation.count(IntellijReadCounter.RELATION_INVENTORY_UNAVAILABLE)
        }
    }
}

private fun RelationRequest.prepareInventory(
    collector: IntellijRelationCollector,
    prepare: () -> RelationInventoryPreparation,
    observation: IntellijReadObservation,
    clockNanoseconds: () -> Long,
    inventories: IntellijReferenceInventoryReuse,
): RelationInventoryPreparation =
    when (val reused = inventories.find(this, collector)) {
        ReferenceInventoryLookup.Miss -> prepareNativeInventory(prepare, observation, clockNanoseconds, inventories)
        ReferenceInventoryLookup.Unavailable -> {
            observation.count(IntellijReadCounter.RELATION_INVENTORY_REUSE_REJECTED, meaning.inventoryContributor())
            RelationInventoryPreparation.Unavailable
        }
        is ReferenceInventoryLookup.Found -> {
            observation.count(IntellijReadCounter.RELATION_INVENTORIES_REUSED, meaning.inventoryContributor())
            RelationInventoryPreparation.Prepared(reused.state)
        }
    }

private fun RelationRequest.prepareNativeInventory(
    prepare: () -> RelationInventoryPreparation,
    observation: IntellijReadObservation,
    clockNanoseconds: () -> Long,
    inventories: IntellijReferenceInventoryReuse,
): RelationInventoryPreparation {
    val started = clockNanoseconds()
    val contributor = meaning.inventoryContributor()
    observation.count(IntellijReadCounter.NATIVE_RELATION_INVENTORIES_STARTED, contributor)
    var outcome = IntellijReadCounter.NATIVE_RELATION_INVENTORIES_INTERRUPTED
    try {
        return prepare().also {
            if (it is RelationInventoryPreparation.Prepared) {
                inventories.remember(this, it.state).observe(observation, contributor)
            }
            outcome =
                when (it) {
                    is RelationInventoryPreparation.Prepared -> IntellijReadCounter.NATIVE_RELATION_INVENTORIES_PREPARED
                    RelationInventoryPreparation.Unavailable ->
                        IntellijReadCounter.NATIVE_RELATION_INVENTORIES_INCOMPLETE
                }
        }
    } finally {
        observation.count(outcome, contributor)
        observeRelationElapsed(IntellijReadGauge.RELATION_PREPARATION_NANOS, started, clockNanoseconds, observation)
    }
}

private fun ReferenceInventoryRetention.observe(
    observation: IntellijReadObservation,
    contributor: IntellijReadContributor,
) {
    when (this) {
        ReferenceInventoryRetention.DISABLED -> Unit
        ReferenceInventoryRetention.RETAINED ->
            observation.count(IntellijReadCounter.RELATION_INVENTORY_REUSE_RETAINED, contributor)
        ReferenceInventoryRetention.CAPACITY_EXCEEDED ->
            observation.count(IntellijReadCounter.RELATION_INVENTORY_REUSE_CAPACITY_EXCEEDED, contributor)
        ReferenceInventoryRetention.PROVIDER_INELIGIBLE,
        ReferenceInventoryRetention.CURSOR_ALREADY_ADVANCED ->
            observation.count(IntellijReadCounter.RELATION_INVENTORY_REUSE_INELIGIBLE, contributor)
    }
}

private fun RelationMeaning.inventoryContributor(): IntellijReadContributor =
    when (this) {
        RelationMeaning.References -> IntellijReadContributor.RELATION_REFERENCES
        RelationMeaning.Callers -> IntellijReadContributor.RELATION_CALLERS
        RelationMeaning.Callees -> IntellijReadContributor.RELATION_CALLEES
        RelationMeaning.Implementations -> IntellijReadContributor.RELATION_IMPLEMENTATIONS
        RelationMeaning.Inheritors -> IntellijReadContributor.RELATION_INHERITORS
        RelationMeaning.Overrides -> IntellijReadContributor.RELATION_OVERRIDES
        RelationMeaning.Supers -> IntellijReadContributor.RELATION_SUPERS
        RelationMeaning.TypeUses -> IntellijReadContributor.RELATION_TYPE_USES
    }

/** Actual restored locator ordinals only; this cannot observe work performed inside native provider APIs. */
internal fun observeRelationLocatorRestoration(
    request: RelationRequest,
    restoredOrdinal: RelationProviderPosition,
    observation: IntellijReadObservation,
) {
    val admitted =
        when (val position = request.position) {
            RelationReadPosition.Start -> RelationProviderPosition.Zero
            is RelationReadPosition.Resume -> position.continuation.providerState.consumedLocatorCount
        }
    if (restoredOrdinal.value < admitted.value) observation.count(IntellijReadCounter.RELATION_REPLAYED_PREFIX)
}

private fun observeRelationElapsed(
    gauge: IntellijReadGauge,
    started: Long,
    clockNanoseconds: () -> Long,
    observation: IntellijReadObservation,
) {
    when (val elapsed = IntellijReadGaugeValue.parse((clockNanoseconds() - started).coerceAtLeast(0L))) {
        is Refinement.Refined -> observation.measure(gauge, elapsed.value)
        is Refinement.Rejected -> error("Monotone elapsed measurement cannot be negative")
    }
}

private sealed interface RelationLocatorConsumption {
    data class Continue(val state: RelationProviderState) : RelationLocatorConsumption

    data object Halted : RelationLocatorConsumption
}

private fun consumeRelationLocator(
    retained: RelationProviderState,
    locator: RelationProviderLocator,
    collector: IntellijRelationCollector,
    confirm: (RelationProviderState, RelationProviderLocator) -> Boolean,
): RelationLocatorConsumption {
    val continued = confirm(retained, locator)
    val next =
        if (collector.providerItemConsumed) {
            val consumed = retained.consume(collector.providerConsumption)
            if (!collector.retainProviderState(consumed)) return RelationLocatorConsumption.Halted
            consumed
        } else retained
    return if (continued) RelationLocatorConsumption.Continue(next) else RelationLocatorConsumption.Halted
}
