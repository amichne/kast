package io.github.amichne.kast.runtime.hosted

import com.intellij.openapi.Disposable
import com.intellij.openapi.components.Service
import com.intellij.openapi.project.Project
import io.github.amichne.kast.kernel.ElapsedTimeLimitMillis
import io.github.amichne.kast.kernel.ReadLimitParameter
import io.github.amichne.kast.kernel.ReadLimits
import io.github.amichne.kast.kernel.Refinement
import io.github.amichne.kast.kernel.ResourceBudget
import io.github.amichne.kast.kernel.WorkUnitLimit
import io.github.amichne.kast.relation.contract.CallbackParameterIdentity
import io.github.amichne.kast.relation.contract.CallbackParameterSummary
import io.github.amichne.kast.relation.contract.CallbackReadmission
import io.github.amichne.kast.relation.contract.CallbackSummaryCacheLookup
import io.github.amichne.kast.relation.contract.CallbackSummaryCachePort
import io.github.amichne.kast.relation.contract.CallbackSummaryCachePreparationPort
import io.github.amichne.kast.relation.contract.RelationRequest
import io.github.amichne.kast.relation.contract.RelationWorkCount
import io.github.amichne.kast.relation.intellij.dependency.IntellijSemanticDependencyCapture
import io.github.amichne.kast.relation.intellij.dependency.SemanticDependencyCapture
import io.github.amichne.kast.relation.intellij.dependency.SemanticDependencyCaptureFailure
import io.github.amichne.kast.relation.service.callback.SemanticCallbackFactStore
import io.github.amichne.kast.relation.service.callback.SemanticCallbackLookup
import io.github.amichne.kast.relation.service.callback.SemanticCallbackPublication
import io.github.amichne.kast.workspace.contract.LiveSemanticReadAuthority
import io.github.amichne.kast.workspace.contract.WorkspaceModuleIdentity
import io.github.amichne.kast.workspace.contract.WorkspaceSearchScopeModel
import io.github.amichne.kast.workspace.contract.dependency.SemanticDependencySnapshot
import io.github.amichne.kast.workspace.intellij.read.IntellijReadCounter
import io.github.amichne.kast.workspace.intellij.read.hosted.HostedSemanticReadContext

/** Project lifetime facts are separate from strict epoch-bound references and continuations. */
@Service(Service.Level.PROJECT)
class HostedSemanticCallbackFacts : Disposable {
    private sealed interface State {
        data object Empty : State

        data class Active(val limits: ReadLimits, val store: SemanticCallbackFactStore) : State

        data object Retired : State
    }

    private var state: State = State.Empty

    @Synchronized
    internal fun preparation(
        project: Project,
        context: HostedSemanticReadContext,
    ): CallbackSummaryCachePreparationPort =
        when (val selected = selectStore(context.limits)) {
            is Refinement.Refined ->
                HostedCallbackFactPreparation(
                    project,
                    context.authority,
                    context.model,
                    context.limits,
                    context.observation,
                    selected.value,
                )
            is Refinement.Rejected -> CallbackSummaryCachePreparationPort.Disabled
        }

    internal enum class StoreSelectionFailure {
        RETIRED
    }

    @Synchronized
    internal fun selectStore(limits: ReadLimits): Refinement<SemanticCallbackFactStore, StoreSelectionFailure> {
        val current =
            when (val previous = state) {
                State.Retired -> return Refinement.Rejected(StoreSelectionFailure.RETIRED)
                State.Empty -> State.Active(limits, SemanticCallbackFactStore(limits)).also { state = it }
                is State.Active ->
                    if (ReadLimitParameter.entries.all { previous.limits[it] == limits[it] }) previous
                    else {
                        previous.store.retire()
                        State.Active(limits, SemanticCallbackFactStore(limits)).also { state = it }
                    }
            }
        return Refinement.Refined(current.store)
    }

    @Synchronized
    override fun dispose() {
        when (val current = state) {
            is State.Active -> current.store.retire()
            State.Empty,
            State.Retired -> Unit
        }
        state = State.Retired
    }
}

/** Prepares the project fact store for one read; it takes only the read facts it uses, not the whole read context. */
internal class HostedCallbackFactPreparation(
    private val project: Project,
    private val authority: LiveSemanticReadAuthority,
    private val model: WorkspaceSearchScopeModel,
    private val limits: ReadLimits,
    private val observation: io.github.amichne.kast.workspace.intellij.read.IntellijReadObservation,
    private val store: SemanticCallbackFactStore,
) : CallbackSummaryCachePreparationPort {
    private val attempts =
        HostedCallbackDependencyAttempts(
            observation,
            model.sourceRoots.mapTo(linkedSetOf<HostedCallbackDependencyUniverse>()) {
                HostedCallbackDependencyUniverse.Forward(it.module)
            } + HostedCallbackDependencyUniverse.WholeWorkspace,
        )

    override fun prepare(
        request: RelationRequest,
        remaining: ResourceBudget,
        currentBudget: () -> Refinement<ResourceBudget, io.github.amichne.kast.kernel.PositiveLimitFailure>,
        charge: (RelationWorkCount) -> Unit,
    ): CallbackSummaryCachePort {
        if (
            request.meaning != io.github.amichne.kast.relation.contract.RelationMeaning.Callers &&
                request.meaning != io.github.amichne.kast.relation.contract.RelationMeaning.Callees
        )
            return CallbackSummaryCachePort.Disabled
        // Root-filtered epochs do not prove unchanged external SDK/classpath inputs.
        // Capture and use therefore share the caller's exact native read action.
        val allowance =
            when (val admitted = optionalPreparationBudget(remaining)) {
                is Refinement.Refined -> admitted.value
                is Refinement.Rejected -> return CallbackSummaryCachePort.Disabled
            }
        val accounting = HostedCallbackCaptureAllowance(allowance)
        val nativeRead = IntellijSemanticDependencyCapture(limits, observation).openRead(project, authority, model)
        val capture =
            object : HostedCallbackDependencyCapture {
                override fun capture(
                    roots: Set<WorkspaceModuleIdentity>,
                    budget: ResourceBudget,
                ): Refinement<SemanticDependencySnapshot, SemanticDependencyCaptureFailure> =
                    when (
                        val result =
                            nativeRead.capture(
                                roots,
                                budget,
                                onCost = {
                                    accounting.record(it)
                                    charge(measuredWork(it.workUnits))
                                },
                            )
                    ) {
                        is SemanticDependencyCapture.Captured -> Refinement.Refined(result.snapshot)
                        is SemanticDependencyCapture.Unavailable -> Refinement.Rejected(result.cause)
                    }

                override fun finishNativeRead() = nativeRead.finishNativeRead()
            }
        return HostedCallbackFactCache(
            HostedReadCallbackPartitions(
                model,
                attempts,
                accounting,
                currentBudget,
                observation,
                capture,
            ),
            store,
            observation,
        )
    }
}

/** One complete query observation supplies smaller per-formal dependency partitions. */
internal class HostedCallbackFactCache(
    private val dependencies: HostedCallbackDependencyPartitions,
    private val store: SemanticCallbackFactStore,
    private val observation: io.github.amichne.kast.workspace.intellij.read.IntellijReadObservation,
) : CallbackSummaryCachePort {
    constructor(
        captured: SemanticDependencySnapshot,
        store: SemanticCallbackFactStore,
        observation: io.github.amichne.kast.workspace.intellij.read.IntellijReadObservation,
    ) : this(HostedCapturedCallbackPartitions(captured), store, observation)

    override fun finishNativeRead() = dependencies.finishNativeRead()

    override val namedRelations: io.github.amichne.kast.relation.contract.NamedRelationCachePort =
        HostedNamedRelationFacts(store, observation) { request ->
            if (request.meaning == io.github.amichne.kast.relation.contract.RelationMeaning.Callers)
                dependencies.whole()
            else dependencies.forward(request.subject)
        }
    override val suppliers: io.github.amichne.kast.relation.contract.CallbackSupplierCachePort =
        HostedCallbackSupplierFacts(dependencies::whole, store, observation)

    override fun find(
        formal: CallbackParameterIdentity,
        readmit: (CallbackParameterSummary) -> CallbackReadmission<CallbackParameterSummary>,
    ): CallbackSummaryCacheLookup {
        val snapshot =
            when (val admitted = dependencies.forward(formal.callable)) {
                is HostedCallbackPartition.Available -> admitted.snapshot
                is HostedCallbackPartition.Rejected -> {
                    observation.count(IntellijReadCounter.SEMANTIC_FACT_DEPENDENCY_REJECTIONS)
                    return CallbackSummaryCacheLookup.Miss
                }
            }
        return when (val cached = store.find(snapshot, formal)) {
            SemanticCallbackLookup.Missing -> CallbackSummaryCacheLookup.Miss
            is SemanticCallbackLookup.Current -> {
                CallbackSummaryCacheLookup.Found(cached.summary)
            }
            is SemanticCallbackLookup.Reusable -> restore(snapshot, formal, readmit(cached.previous))
            is SemanticCallbackLookup.Invalidated -> {
                observation.count(IntellijReadCounter.SEMANTIC_FACT_PARTITIONS_INVALIDATED)
                observation.count(IntellijReadCounter.SEMANTIC_FACT_DEPENDENCY_REJECTIONS)
                CallbackSummaryCacheLookup.Miss
            }
            is SemanticCallbackLookup.Rejected -> {
                observation.count(IntellijReadCounter.SEMANTIC_FACT_GENERATIONS_REJECTED)
                CallbackSummaryCacheLookup.Miss
            }
        }
    }

    private fun restore(
        snapshot: SemanticDependencySnapshot,
        formal: CallbackParameterIdentity,
        restored: CallbackReadmission<CallbackParameterSummary>,
    ): CallbackSummaryCacheLookup {
        val summary =
            when (restored) {
                is Refinement.Refined -> restored.value
                is Refinement.Rejected -> {
                    observation.count(IntellijReadCounter.SEMANTIC_FACT_DEPENDENCY_REJECTIONS)
                    return CallbackSummaryCacheLookup.Miss
                }
            }
        if (summary.formal != formal) {
            observation.count(IntellijReadCounter.SEMANTIC_FACT_DEPENDENCY_REJECTIONS)
            return CallbackSummaryCacheLookup.Miss
        }
        return when (store.publish(snapshot, summary)) {
            SemanticCallbackPublication.Published -> {
                observation.count(IntellijReadCounter.SEMANTIC_FACT_GENERATIONS_PUBLISHED)
                CallbackSummaryCacheLookup.Found(summary)
            }
            SemanticCallbackPublication.CapacityExceeded -> {
                observation.count(IntellijReadCounter.SEMANTIC_FACT_GENERATIONS_REJECTED)
                CallbackSummaryCacheLookup.Found(summary)
            }
            is SemanticCallbackPublication.Rejected -> {
                observation.count(IntellijReadCounter.SEMANTIC_FACT_GENERATIONS_REJECTED)
                CallbackSummaryCacheLookup.Miss
            }
        }
    }

    override fun admitted(summary: CallbackParameterSummary) {
        observation.count(IntellijReadCounter.SEMANTIC_FACT_PARTITIONS_REUSED)
    }

    override fun retain(summary: CallbackParameterSummary) {
        val snapshot =
            when (val admitted = dependencies.forward(summary.formal.callable)) {
                is HostedCallbackPartition.Available -> admitted.snapshot
                is HostedCallbackPartition.Rejected -> {
                    observation.count(IntellijReadCounter.SEMANTIC_FACT_GENERATIONS_REJECTED)
                    return
                }
            }
        observation.count(IntellijReadCounter.SEMANTIC_FACT_PARTITIONS_EXTRACTED)
        observation.count(
            when (store.publish(snapshot, summary)) {
                SemanticCallbackPublication.Published -> IntellijReadCounter.SEMANTIC_FACT_GENERATIONS_PUBLISHED
                SemanticCallbackPublication.CapacityExceeded,
                is SemanticCallbackPublication.Rejected -> IntellijReadCounter.SEMANTIC_FACT_GENERATIONS_REJECTED
            }
        )
    }
}

/** Optional preparation may consume at most one quarter of the current grant, leaving room for ordinary extraction. */
internal fun optionalPreparationBudget(
    budget: ResourceBudget
): Refinement<ResourceBudget, io.github.amichne.kast.kernel.PositiveLimitFailure> {
    val bounded =
        when (budget) {
            ResourceBudget.RunnerControlled -> return Refinement.Refined(budget)
            is ResourceBudget.Bounded -> budget
        }
    val work =
        when (val parsed = WorkUnitLimit.parse(bounded.workUnitLimit.value / 4)) {
            is Refinement.Refined -> parsed.value
            is Refinement.Rejected -> return parsed
        }
    val time =
        when (val parsed = ElapsedTimeLimitMillis.parse(bounded.elapsedTimeLimit.value / 4)) {
            is Refinement.Refined -> parsed.value
            is Refinement.Rejected -> return parsed
        }
    return Refinement.Refined(bounded.copy(workUnitLimit = work, elapsedTimeLimit = time))
}

private fun measuredWork(work: Long): RelationWorkCount =
    when (val count = RelationWorkCount.parse(work)) {
        is Refinement.Refined -> count.value
        is Refinement.Rejected -> error("Nonnegative measured preparation work lost its proof")
    }

internal sealed interface HostedCallbackPartition {
    data class Available(val snapshot: SemanticDependencySnapshot) : HostedCallbackPartition

    data class Rejected(val cause: HostedCallbackPartitionFailure) : HostedCallbackPartition
}

internal sealed interface HostedCallbackPartitionFailure {
    data object SourceNotInventoried : HostedCallbackPartitionFailure

    data object AmbiguousSourceOwnership : HostedCallbackPartitionFailure

    data object NativeReadEnded : HostedCallbackPartitionFailure

    data object CaptureUniverseMismatch : HostedCallbackPartitionFailure

    data class Capture(val cause: SemanticDependencyCaptureFailure) : HostedCallbackPartitionFailure

    data class ParentBudget(val cause: io.github.amichne.kast.kernel.PositiveLimitFailure) :
        HostedCallbackPartitionFailure

    data class PreparationBudget(val cause: HostedCallbackCaptureBudgetFailure) : HostedCallbackPartitionFailure

    data class UncapturedModules(val modules: Set<WorkspaceModuleIdentity>) : HostedCallbackPartitionFailure

    data class Dependency(val cause: io.github.amichne.kast.workspace.contract.dependency.SemanticDependencyFailure) :
        HostedCallbackPartitionFailure

    data class Inventory(val cause: io.github.amichne.kast.workspace.contract.dependency.SemanticInventoryFailure) :
        HostedCallbackPartitionFailure

    data class Snapshot(
        val cause: io.github.amichne.kast.workspace.contract.dependency.SemanticSnapshotAdmissionFailure
    ) : HostedCallbackPartitionFailure

    data class ResolutionInputs(
        val cause: io.github.amichne.kast.workspace.contract.dependency.SemanticResolutionInputFailure
    ) : HostedCallbackPartitionFailure
}
