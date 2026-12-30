package io.github.amichne.kast.query.contract

import io.github.amichne.kast.kernel.Refinement
import io.github.amichne.kast.kernel.ResourceBudget
import io.github.amichne.kast.kernel.ResultLimit
import io.github.amichne.kast.relation.contract.RelationFact
import io.github.amichne.kast.relation.contract.RelationMeaning
import io.github.amichne.kast.relation.contract.RelationReadRejection
import io.github.amichne.kast.relation.contract.RelationReferenceOccurrence
import io.github.amichne.kast.source.contract.SourceReadRejection
import io.github.amichne.kast.source.contract.SourceTextProjection
import io.github.amichne.kast.source.contract.SourceTextWithheldReason
import io.github.amichne.kast.symbol.contract.DirectCallGap
import io.github.amichne.kast.symbol.contract.SymbolDescription
import io.github.amichne.kast.symbol.contract.SymbolDiscoveryRejection
import io.github.amichne.kast.symbol.contract.SymbolDiscoverySelection
import io.github.amichne.kast.symbol.contract.SymbolExactRejection
import io.github.amichne.kast.symbol.contract.SymbolSelector
import io.github.amichne.kast.traversal.contract.TraversalRejection
import io.github.amichne.kast.workspace.contract.SemanticReadAuthority
import io.github.amichne.kast.workspace.contract.UnimportedSourceRoots
import java.util.Collections

/** One plan-wide budget. Child discovery and relation calls receive only remaining authority. */
data class QueryBudget(
    val resources: ResourceBudget,
    val returnedBytes: QueryByteLimit,
    val checkpointBytes: QueryByteLimit,
    val pageResults: ResultLimit,
) {
    constructor(
        resources: ResourceBudget.Bounded,
        returnedBytes: QueryByteLimit,
        checkpointBytes: QueryByteLimit = QueryByteLimit.DefaultCheckpoint,
    ) : this(resources, returnedBytes, checkpointBytes, resources.resultLimit)

    val storage: QueryStorageAllowance =
        when (resources) {
            is ResourceBudget.Bounded -> QueryStorageAllowance.Bounded(checkpointBytes)
            ResourceBudget.RunnerControlled -> QueryStorageAllowance.Unlimited
        }

    val outputResults: ResultLimit =
        when (resources) {
            is ResourceBudget.Bounded -> resources.resultLimit
            ResourceBudget.RunnerControlled -> pageResults
        }
}

enum class QueryExecutionRequestFailure {
    REFERENCE_LEASE_MISMATCH,
    CHECKPOINT_MISMATCH,
}

class QueryExecutionRequest
private constructor(
    val plan: AdmittedQueryPlan,
    val lease: SemanticReadAuthority,
    val budget: QueryBudget,
    val checkpoint: QueryCheckpoint?,
    val acceptedCompleteness: QueryAcceptedCompleteness,
) {
    companion object {
        fun create(
            plan: AdmittedQueryPlan,
            lease: SemanticReadAuthority,
            budget: QueryBudget,
            checkpoint: QueryCheckpoint? = null,
            acceptedCompleteness: QueryAcceptedCompleteness = QueryAcceptedCompleteness.PARTIAL,
        ): Refinement<QueryExecutionRequest, QueryExecutionRequestFailure> {
            val referenceLeases =
                when (plan) {
                    is AdmittedQueryPlan.Impact -> listOf(plan.source.lease)
                    is AdmittedQueryPlan.ExactReferences -> plan.source.values.map { it.lease }
                    is AdmittedQueryPlan.Retained -> listOf(plan.source.lease)
                    is AdmittedQueryPlan.Symbols,
                    is AdmittedQueryPlan.Text,
                    is AdmittedQueryPlan.Location -> emptyList()
                }
            if (checkpoint != null && (checkpoint.plan != plan || checkpoint.lease != lease)) {
                return Refinement.Rejected(QueryExecutionRequestFailure.CHECKPOINT_MISMATCH)
            }
            return if ((referenceLeases + plan.composedInputLeases()).any { it != lease }) {
                Refinement.Rejected(QueryExecutionRequestFailure.REFERENCE_LEASE_MISMATCH)
            } else {
                Refinement.Refined(QueryExecutionRequest(plan, lease, budget, checkpoint, acceptedCompleteness))
            }
        }
    }
}

/** Exact symbol plus every retained relation edge that established its presence. */
data class QuerySymbol(
    val description: SymbolDescription,
    val connections: List<RelationFact>,
    val source: QuerySymbolSource = QuerySymbolSource.Pending,
    val facts: QuerySymbolFacts = QuerySymbolFacts.Pending,
    val arrival: QueryArrivalEvidence = QueryArrivalEvidence.None,
    val walkArrival: QueryWalkArrival = QueryWalkArrival.None,
    val textMatches: QueryTextMatches = QueryTextMatches.Empty,
) {
    init {
        require(arrival !is QueryArrivalEvidence.Proven || arrival.facts.all(connections::contains))
        require(walkArrival !is QueryWalkArrival.Proven || walkArrival.records.all { it.fact in connections })
        require(textMatches.belongsTo(description.selector))
    }

    val selector: SymbolSelector
        get() = description.selector
}

/** Occurrence identity survives independently of any declaration projection. */
sealed interface QueryOccurrence {
    data class Reference(val value: RelationReferenceOccurrence) : QueryOccurrence

    data class Declaration(val symbol: QuerySymbol, val fact: RelationFact) : QueryOccurrence {
        init {
            require(fact in symbol.connections)
        }
    }
}

/** Source is obtained only after exact-symbol admission, within the same read authority. */
sealed interface QuerySymbolSource {
    data object Pending : QuerySymbolSource

    data class Returned(val value: SourceTextProjection.Returned) : QuerySymbolSource

    data class Rejected(val reason: SourceReadRejection) : QuerySymbolSource

    data class Withheld(val reason: SourceTextWithheldReason) : QuerySymbolSource
}

sealed interface QueryItemFailure {
    data class Refinement(
        val candidate: SymbolDiscoverySelection,
        val reason: SymbolExactRejection,
    ) : QueryItemFailure

    data class Visibility(
        val selector: SymbolSelector,
        val reason: SourceReadRejection,
    ) : QueryItemFailure

    data class ExactReference(
        val selector: SymbolSelector,
        val reason: SymbolExactRejection,
    ) : QueryItemFailure

    data class PredicateUnproven(val selector: SymbolSelector) : QueryItemFailure

    data class Source(val selector: SymbolSelector, val reason: QuerySourceFailure) : QueryItemFailure

    data class Facts(val selector: SymbolSelector, val reason: QueryFactsFailure) : QueryItemFailure

    data class Relation(
        val selector: SymbolSelector,
        val meaning: RelationMeaning,
        val reason: RelationReadRejection,
    ) : QueryItemFailure

    data class Walk(
        val selector: SymbolSelector,
        val meaning: RelationMeaning,
        val reason: TraversalRejection,
    ) : QueryItemFailure

    /** No call was found, and [reason] does not let the search prove that there is none. */
    data class CallAbsence(val selector: SymbolSelector, val reason: QueryCallAbsenceFailure) : QueryItemFailure
}

sealed interface QueryCallAbsenceFailure {
    data class CanMissCalls(val gap: DirectCallGap) : QueryCallAbsenceFailure

    /** A reference in code is neither a call nor a known other use, so it can be a call. */
    data object UnclassifiedReference : QueryCallAbsenceFailure
}

sealed interface QuerySourceFailure {
    data class EnumerationIncomplete(
        val qualification: io.github.amichne.kast.source.contract.SourceReadQualification
    ) : QuerySourceFailure

    data class Rejected(val reason: SourceReadRejection) : QuerySourceFailure

    data class Withheld(val reason: SourceTextWithheldReason) : QuerySourceFailure
}

data class QueryResult(
    val rows: QueryRows,
    val failures: List<QueryItemFailure>,
    val omissions: List<QueryRelationOmission> = emptyList(),
    val walkObservations: List<QueryWalkObservation> = emptyList(),
    val referenceObservations: List<RelationReferenceOccurrence> = emptyList(),
    val discoveryObservations: List<QueryDiscoveryObservation> = emptyList(),
    val relationObservations: List<QueryRelationObservation> = emptyList(),
)

enum class QueryCountFailure {
    NEGATIVE
}

@JvmInline
value class QueryCount private constructor(val value: Int) {
    companion object {
        fun parse(raw: Int): Refinement<QueryCount, QueryCountFailure> =
            if (raw < 0) {
                Refinement.Rejected(QueryCountFailure.NEGATIVE)
            } else {
                Refinement.Refined(QueryCount(raw))
            }
    }
}

enum class QueryLimitation {
    RESULT_LIMIT_REACHED,
    BYTE_LIMIT_REACHED,
    WORK_LIMIT_REACHED,
    TIME_LIMIT_REACHED,
    DISCOVERY_INCOMPLETE,
    REFINEMENT_INCOMPLETE,
    VISIBILITY_INCOMPLETE,
    SOURCE_INCOMPLETE,
    FACTS_INCOMPLETE,
    RELATION_INCOMPLETE,
    TRAVERSAL_INCOMPLETE,
    ROW_SELECTION_INCOMPLETE,
    IMPACT_COVERAGE_UNPROVEN,
    EXECUTION_INCOMPLETE,
}

sealed interface QueryCoverage {
    data class Complete(val resultCount: QueryCount) : QueryCoverage

    class Qualified
    private constructor(
        val knownMinimum: QueryCount,
        val limitations: List<QueryLimitation>,
    ) : QueryCoverage {
        companion object {
            fun create(
                knownMinimum: QueryCount,
                limitations: Set<QueryLimitation>,
            ): Refinement<Qualified, QueryCollectionFailure> =
                if (limitations.isEmpty()) {
                    Refinement.Rejected(QueryCollectionFailure.EMPTY)
                } else {
                    Refinement.Refined(
                        Qualified(knownMinimum, Collections.unmodifiableList(limitations.sortedBy { it.ordinal }))
                    )
                }
        }

        override fun equals(other: Any?): Boolean =
            other is Qualified && knownMinimum == other.knownMinimum && limitations == other.limitations

        override fun hashCode(): Int = 31 * knownMinimum.hashCode() + limitations.hashCode()
    }
}

sealed interface QueryExecutionResult {
    val workUsage: QueryWorkUsage
        get() = QueryWorkUsage.Unobserved

    fun observedWork(count: QueryWorkCount): QueryExecutionResult =
        when (this) {
            is Complete -> Complete.create(result, coverage, QueryWorkUsage.Observed(count))
            is Qualified -> copy(workUsage = QueryWorkUsage.Observed(count))
            is ImpactRejected -> this
            is Rejected -> this
            is SourceRootsNotImported -> this
        }

    sealed interface Rejection : QueryExecutionResult

    data class ImpactRejected(val failure: QueryImpactExecutionFailure) : Rejection

    /**
     * Source files lie in source roots that the imported Gradle model owns but the IDE has not imported, so no index
     * covers them. Import the workspace again before you trust an empty or partial answer; [roots] names each one.
     */
    data class SourceRootsNotImported(val roots: UnimportedSourceRoots) : Rejection

    @ConsistentCopyVisibility
    data class Complete
    private constructor(
        val result: QueryResult,
        val coverage: QueryCoverage.Complete,
        override val workUsage: QueryWorkUsage = QueryWorkUsage.Unobserved,
    ) : QueryExecutionResult {
        companion object {
            /** Terminal qualifications cannot be erased by labeling the detached evidence complete. */
            fun create(
                result: QueryResult,
                coverage: QueryCoverage.Complete,
                workUsage: QueryWorkUsage = QueryWorkUsage.Unobserved,
            ): QueryExecutionResult {
                val snapshot =
                    result.copy(
                        failures = Collections.unmodifiableList(result.failures.toList()),
                        omissions = Collections.unmodifiableList(result.omissions.toList()),
                        walkObservations = Collections.unmodifiableList(result.walkObservations.toList()),
                        referenceObservations = Collections.unmodifiableList(result.referenceObservations.toList()),
                        discoveryObservations = Collections.unmodifiableList(result.discoveryObservations.toList()),
                        relationObservations = Collections.unmodifiableList(result.relationObservations.toList()),
                    )
                return if (snapshot.hasUnresolvedRequiredEvidence()) {
                    Rejected(QueryExecutionRejection.INTERNAL_CONTRACT_VIOLATION)
                } else {
                    Complete(snapshot, coverage, workUsage)
                }
            }
        }
    }

    data class Qualified(
        val result: QueryResult,
        val coverage: QueryCoverage.Qualified,
        val continuation: QueryContinuationState =
            QueryContinuationState.Terminal(QueryTerminalReason.UPSTREAM_INCOMPLETE),
        override val workUsage: QueryWorkUsage = QueryWorkUsage.Unobserved,
        val investigationCompletion: QueryInvestigationCompletion = QueryInvestigationCompletion.NotEstablished,
    ) : QueryExecutionResult

    data class Rejected(
        val reason: QueryExecutionRejection,
        val discoveryReason: SymbolDiscoveryRejection? = null,
    ) : Rejection {
        companion object {
            /** A discovery rejection the caller can correct keeps its cause on the public execution rejection. */
            fun discovery(reason: SymbolDiscoveryRejection): Rejected =
                Rejected(
                    when (reason) {
                        SymbolDiscoveryRejection.SCOPE_SOURCE_SET_NOT_IN_MODEL ->
                            QueryExecutionRejection.DISCOVERY_SOURCE_SET_NOT_IN_MODEL
                        SymbolDiscoveryRejection.SCOPE_DIRECTORY_OUTSIDE_SOURCE_ROOTS ->
                            QueryExecutionRejection.DISCOVERY_DIRECTORY_OUTSIDE_SOURCE_ROOTS
                        SymbolDiscoveryRejection.SCOPE_DIRECTORY_IN_EXCLUDED_SOURCE_ROOTS ->
                            QueryExecutionRejection.DISCOVERY_DIRECTORY_IN_EXCLUDED_SOURCE_ROOTS
                        SymbolDiscoveryRejection.SCOPE_DIRECTORY_ABSENT ->
                            QueryExecutionRejection.DISCOVERY_DIRECTORY_ABSENT
                        SymbolDiscoveryRejection.NAME_COMPILER_GENERATED ->
                            QueryExecutionRejection.DISCOVERY_NAME_COMPILER_GENERATED
                        SymbolDiscoveryRejection.WORKSPACE_NOT_READY,
                        SymbolDiscoveryRejection.STALE_GENERATION,
                        SymbolDiscoveryRejection.SCOPE_REJECTED,
                        SymbolDiscoveryRejection.WORKSPACE_INDEX_UNAVAILABLE,
                        SymbolDiscoveryRejection.PROVIDER_UNAVAILABLE,
                        SymbolDiscoveryRejection.COMPILER_CONTRACT_VIOLATION ->
                            QueryExecutionRejection.DISCOVERY_REJECTED
                    },
                    reason,
                )
        }
    }
}

internal fun QueryResult.hasUnresolvedRequiredEvidence(): Boolean =
    // Connectivity alone cannot prove seed accounting or exhaustion of every required expansion.
    (rows is QueryRows.ImpactWitness) ||
        (rows is QueryRows.ValuePaths && !rows.hasCompleteAccounting()) ||
        failures.isNotEmpty() ||
        omissions.isNotEmpty() ||
        walkObservations.hasUnresolvedWalkEvidence() ||
        discoveryObservations.any { it.progress is QueryDiscoveryProgress.Blocked } ||
        relationObservations.any { it.coverage is QueryRelationCoverage.TerminalIncomplete } ||
        relationObservations
            .groupBy { it.question }
            .values
            .any { it.last().coverage !is QueryRelationCoverage.Exhausted }

/** Detached execution proof. Implementations must retain no live compiler/PSI objects. */
interface QueryCheckpoint {
    val plan: AdmittedQueryPlan
    val lease: SemanticReadAuthority
    /** Conservative retained-state accounting used by bounded host stores. */
    val retainedBytes: Long

    /** Conservative fallback for checkpoints without a graph-aware immutable-owner estimate. */
    fun retainedBytes(graph: QueryImpactRetainedGraph): Long = retainedBytes
}

enum class QueryTerminalReason {
    UPSTREAM_INCOMPLETE,
    OUTPUT_ITEM_TOO_LARGE,
    CHECKPOINT_CAPACITY_EXCEEDED,
    NO_PROGRESS,
    COMPLETENESS_KNOWN_PARTIAL,
}

sealed interface QueryContinuationState {
    data class Resumable(val checkpoint: QueryCheckpoint) : QueryContinuationState

    data class Terminal(val reason: QueryTerminalReason) : QueryContinuationState
}
