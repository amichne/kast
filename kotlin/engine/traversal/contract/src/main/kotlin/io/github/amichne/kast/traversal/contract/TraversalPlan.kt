package io.github.amichne.kast.traversal.contract

import io.github.amichne.kast.kernel.ElapsedTimeLimitMillis
import io.github.amichne.kast.kernel.Refinement
import io.github.amichne.kast.kernel.ResourceBudget
import io.github.amichne.kast.kernel.ResultLimit
import io.github.amichne.kast.kernel.WorkUnitLimit
import io.github.amichne.kast.relation.contract.RelationBudget
import io.github.amichne.kast.relation.contract.RelationEndpoint
import io.github.amichne.kast.relation.contract.RelationMeaning
import io.github.amichne.kast.relation.contract.RelationScopeFingerprint
import io.github.amichne.kast.relation.contract.RelationSearchBoundary
import io.github.amichne.kast.relation.contract.RunnerControlledRelationBudget
import io.github.amichne.kast.symbol.contract.SymbolSearchScope
import io.github.amichne.kast.symbol.contract.SymbolSelector
import java.nio.charset.StandardCharsets
import java.security.MessageDigest

private const val TRAVERSAL_IDENTITY_FINGERPRINT_LENGTH = 64

enum class TraversalPositiveLimitFailure {
    NOT_POSITIVE
}

@JvmInline
value class TraversalByteLimit private constructor(val value: Long) {
    companion object {
        /**
         * Proof transition: `Long -> Refinement<TraversalByteLimit, TraversalPositiveLimitFailure>`.
         *
         * Establishes a finite positive bound for returned detached relation-fact bytes.
         * [TraversalPositiveLimitFailure] is the closed expected failure. Raw byte limits may be extracted only at
         * request admission, traversal accounting, or transport.
         */
        fun parse(raw: Long): Refinement<TraversalByteLimit, TraversalPositiveLimitFailure> =
            if (raw > 0L) Refinement.Refined(TraversalByteLimit(raw))
            else Refinement.Rejected(TraversalPositiveLimitFailure.NOT_POSITIVE)
    }
}

@JvmInline
value class TraversalDepthLimit private constructor(val value: Int) {
    companion object {
        /**
         * Proof transition: `Int -> Refinement<TraversalDepthLimit, TraversalPositiveLimitFailure>`.
         *
         * Establishes a finite positive maximum semantic hop depth. [TraversalPositiveLimitFailure] is the closed
         * expected failure. Raw depth limits may be extracted only at request admission or transport.
         */
        fun parse(raw: Int): Refinement<TraversalDepthLimit, TraversalPositiveLimitFailure> =
            if (raw > 0) Refinement.Refined(TraversalDepthLimit(raw))
            else Refinement.Rejected(TraversalPositiveLimitFailure.NOT_POSITIVE)
    }
}

@JvmInline
value class TraversalFrontierLimit private constructor(val value: Int) {
    companion object {
        /**
         * Proof transition: `Int -> Refinement<TraversalFrontierLimit, TraversalPositiveLimitFailure>`.
         *
         * Establishes a finite positive bound on one-hop frontier expansions per run. [TraversalPositiveLimitFailure]
         * is the closed expected failure. Raw frontier limits may be extracted only at request admission or transport.
         */
        fun parse(raw: Int): Refinement<TraversalFrontierLimit, TraversalPositiveLimitFailure> =
            if (raw > 0) Refinement.Refined(TraversalFrontierLimit(raw))
            else Refinement.Rejected(TraversalPositiveLimitFailure.NOT_POSITIVE)
    }
}

/**
 * Which declarations a CALLERS walk asks for at each node. [DECLARED] asks only for calls that bind to the node.
 * [THROUGH_SUPERS] also expands the node's supers, so a call that binds to an overridden declaration joins the walk as
 * one more hop. A call through a super can dispatch to another override, so each such row keeps its supers hop.
 */
enum class TraversalDispatch {
    DECLARED,
    THROUGH_SUPERS,
}

/** Explicit exploration policy. A fan-out cap preserves representative deeper paths with qualified coverage. */
sealed interface TraversalStrategy {
    data object BreadthFirst : TraversalStrategy

    data class BoundedFanOut(val maximumEdgesPerNode: ResultLimit) : TraversalStrategy
}

sealed interface TraversalBudget {
    val resources: ResourceBudget
    val records: ResultLimit
    val returnedBytes: TraversalByteLimit
    val extent: TraversalExtent
    val oneHop: RelationBudget

    data class Bounded(
        override val records: ResultLimit,
        override val returnedBytes: TraversalByteLimit,
        val workUnits: WorkUnitLimit,
        val elapsedTime: ElapsedTimeLimitMillis,
        override val extent: TraversalExtent,
        val frontier: TraversalFrontierLimit,
        override val oneHop: RelationBudget,
    ) : TraversalBudget {
        override val resources = ResourceBudget(records, workUnits, elapsedTime)
    }

    data class RunnerControlled(
        override val records: ResultLimit,
        override val returnedBytes: TraversalByteLimit,
        override val extent: TraversalExtent,
        val oneHopGrant: RunnerControlledRelationBudget,
    ) : TraversalBudget {
        override val resources = ResourceBudget.RunnerControlled
        override val oneHop: RelationBudget = oneHopGrant.value
    }

    fun permitsReturnedBytes(bytes: Long): Boolean =
        resources == ResourceBudget.RunnerControlled || bytes <= returnedBytes.value

    fun permitsFrontier(count: Int): Boolean =
        when (this) {
            is Bounded -> count <= frontier.value
            is RunnerControlled -> true
        }

    fun hasFrontierCapacity(count: Int): Boolean =
        when (this) {
            is Bounded -> count < frontier.value
            is RunnerControlled -> true
        }

    companion object {
        operator fun invoke(
            records: ResultLimit,
            returnedBytes: TraversalByteLimit,
            workUnits: WorkUnitLimit,
            elapsedTime: ElapsedTimeLimitMillis,
            extent: TraversalExtent,
            frontier: TraversalFrontierLimit,
            oneHop: RelationBudget,
        ): Bounded = Bounded(records, returnedBytes, workUnits, elapsedTime, extent, frontier, oneHop)

        operator fun invoke(
            records: ResultLimit,
            returnedBytes: TraversalByteLimit,
            workUnits: WorkUnitLimit,
            elapsedTime: ElapsedTimeLimitMillis,
            depth: TraversalDepthLimit,
            frontier: TraversalFrontierLimit,
            oneHop: RelationBudget,
        ): Bounded =
            Bounded(
                records,
                returnedBytes,
                workUnits,
                elapsedTime,
                TraversalExtent.ThroughDepth(depth),
                frontier,
                oneHop,
            )
    }
}

enum class TraversalPlanFailure {
    DISPATCH_REQUIRES_CALLERS,
    ONE_HOP_RECORD_LIMIT_EXCEEDS_TRAVERSAL,
    ONE_HOP_BYTE_LIMIT_EXCEEDS_TRAVERSAL,
    ONE_HOP_WORK_LIMIT_EXCEEDS_TRAVERSAL,
    ONE_HOP_TIME_LIMIT_EXCEEDS_TRAVERSAL,
}

enum class TraversalResumeFailure {
    SUBJECT_MISMATCH,
    MEANING_MISMATCH,
    SCOPE_MISMATCH,
    GENERATION_MISMATCH,
    IDENTITY_MISMATCH,
}

@JvmInline
value class TraversalIdentityFingerprint internal constructor(val value: String) {
    init {
        require(
            value.length == TRAVERSAL_IDENTITY_FINGERPRINT_LENGTH &&
                value.all { character -> character in '0'..'9' || character in 'a'..'f' }
        )
    }
}

sealed interface TraversalPosition {
    data object Start : TraversalPosition

    @ConsistentCopyVisibility
    data class Resume internal constructor(val continuation: TraversalContinuation) : TraversalPosition
}

/** Exact semantic traversal plan with explicit aggregate and one-hop resource authority. */
class TraversalPlan
private constructor(
    val start: SymbolSelector,
    val meaning: RelationMeaning,
    val budget: TraversalBudget,
    val position: TraversalPosition,
    val identity: TraversalIdentityFingerprint,
    val strategy: TraversalStrategy,
    val expansion: RelationSearchBoundary,
    val dispatch: TraversalDispatch,
) {
    val scope: SymbolSearchScope = expansion.effectiveScope(RelationEndpoint.subject(start))

    /** The relation meanings read at each node, in deterministic read order. */
    val expansionMeanings: List<RelationMeaning> = dispatch.expansionMeanings(meaning)

    fun admitsEndpoint(endpoint: RelationEndpoint): Boolean =
        endpoint.lease == start.lease &&
            ((endpoint.fingerprint == RelationEndpoint.subject(start).fingerprint &&
                endpoint.scope == start.scope &&
                endpoint.constraints == start.constraints) ||
                (endpoint.scope == scope &&
                    endpoint.constraints == expansion.effectiveConstraints(RelationEndpoint.subject(start))))

    companion object {
        /**
         * Proof transition: `(SymbolSelector, RelationMeaning, TraversalBudget) -> Refinement<TraversalPlan,
         * TraversalPlanFailure>`.
         *
         * Establishes one exact root/generation/scope, one closed meaning, and a one-hop budget no stronger than every
         * aggregate traversal bound. [TraversalPlanFailure] is the closed expected failure. Raw selector and numeric
         * extraction may occur only before this public traversal boundary.
         */
        fun start(
            selector: SymbolSelector,
            meaning: RelationMeaning,
            budget: TraversalBudget,
            strategy: TraversalStrategy = TraversalStrategy.BreadthFirst,
            expansion: RelationSearchBoundary = RelationSearchBoundary.RETAINED_SUBJECT,
            dispatch: TraversalDispatch = TraversalDispatch.DECLARED,
        ): Refinement<TraversalPlan, TraversalPlanFailure> =
            admit(
                selector,
                meaning,
                budget,
                TraversalPosition.Start,
                strategy,
                expansion,
                dispatch,
            )

        /**
         * Proof transition: `(SymbolSelector, RelationMeaning, TraversalBudget, TraversalContinuation) ->
         * Refinement<TraversalPlan, TraversalPlanResumeFailure>`.
         *
         * Establishes that explicit new bounds resume only the continuation's exact selector, meaning, root,
         * generation, and scope. [TraversalPlanResumeFailure] is the closed expected failure. Raw continuation decoding
         * may occur only before this public traversal boundary.
         */
        fun resume(
            selector: SymbolSelector,
            meaning: RelationMeaning,
            budget: TraversalBudget,
            continuation: TraversalContinuation,
            strategy: TraversalStrategy = continuation.strategy,
            expansion: RelationSearchBoundary = continuation.expansion,
            dispatch: TraversalDispatch = continuation.dispatch,
        ): Refinement<TraversalPlan, TraversalPlanResumeFailure> {
            val identity = traversalIdentity(selector, meaning, budget, strategy, expansion, dispatch)
            val resumeFailure =
                when {
                    selector.lease != continuation.start.lease -> TraversalResumeFailure.GENERATION_MISMATCH
                    selector.scope != continuation.start.scope -> TraversalResumeFailure.SCOPE_MISMATCH
                    selector.lease.workspaceRoot != continuation.start.lease.workspaceRoot ||
                        selector.fingerprint != continuation.start.fingerprint ->
                        TraversalResumeFailure.SUBJECT_MISMATCH
                    meaning != continuation.meaning -> TraversalResumeFailure.MEANING_MISMATCH
                    identity != continuation.identity -> TraversalResumeFailure.IDENTITY_MISMATCH
                    else -> null
                }
            if (resumeFailure != null) {
                return Refinement.Rejected(TraversalPlanResumeFailure.Resume(resumeFailure))
            }
            return when (
                val admitted =
                    admit(
                        selector,
                        meaning,
                        budget,
                        TraversalPosition.Resume(continuation),
                        strategy,
                        expansion,
                        dispatch,
                    )
            ) {
                is Refinement.Refined -> Refinement.Refined(admitted.value)
                is Refinement.Rejected -> Refinement.Rejected(TraversalPlanResumeFailure.Plan(admitted.failure))
            }
        }

        /**
         * Proof transition: `(SymbolSelector, RelationMeaning, TraversalBudget, TraversalPosition) ->
         * Refinement<TraversalPlan, TraversalPlanFailure>`.
         *
         * Establishes that no one-hop limit exceeds its aggregate traversal authority. [TraversalPlanFailure] is the
         * closed expected failure. Raw values remain at the public start/resume boundary.
         */
        private fun admit(
            selector: SymbolSelector,
            meaning: RelationMeaning,
            budget: TraversalBudget,
            position: TraversalPosition,
            strategy: TraversalStrategy,
            expansion: RelationSearchBoundary,
            dispatch: TraversalDispatch,
        ): Refinement<TraversalPlan, TraversalPlanFailure> =
            when {
                dispatch == TraversalDispatch.THROUGH_SUPERS && meaning != RelationMeaning.Callers ->
                    Refinement.Rejected(TraversalPlanFailure.DISPATCH_REQUIRES_CALLERS)
                budget.oneHop.outputResults.value > budget.records.value ||
                    !budget.oneHop.resources.resultsFitWithin(budget.resources) ->
                    Refinement.Rejected(TraversalPlanFailure.ONE_HOP_RECORD_LIMIT_EXCEEDS_TRAVERSAL)
                budget.oneHop.returnedBytes.value > budget.returnedBytes.value ->
                    Refinement.Rejected(TraversalPlanFailure.ONE_HOP_BYTE_LIMIT_EXCEEDS_TRAVERSAL)
                !budget.oneHop.resources.workFitsWithin(budget.resources) ->
                    Refinement.Rejected(TraversalPlanFailure.ONE_HOP_WORK_LIMIT_EXCEEDS_TRAVERSAL)
                !budget.oneHop.resources.timeFitsWithin(budget.resources) ->
                    Refinement.Rejected(TraversalPlanFailure.ONE_HOP_TIME_LIMIT_EXCEEDS_TRAVERSAL)
                else ->
                    Refinement.Refined(
                        TraversalPlan(
                            selector,
                            meaning,
                            budget,
                            position,
                            traversalIdentity(selector, meaning, budget, strategy, expansion, dispatch),
                            strategy,
                            expansion,
                            dispatch,
                        )
                    )
            }
    }
}

sealed interface TraversalPlanResumeFailure {
    data class Resume(val failure: TraversalResumeFailure) : TraversalPlanResumeFailure

    data class Plan(val failure: TraversalPlanFailure) : TraversalPlanResumeFailure
}

private fun traversalIdentity(
    selector: SymbolSelector,
    meaning: RelationMeaning,
    budget: TraversalBudget,
    strategy: TraversalStrategy,
    expansion: RelationSearchBoundary,
    dispatch: TraversalDispatch,
): TraversalIdentityFingerprint {
    val canonical = buildString {
        appendTraversalField(selector.fingerprint.value)
        appendTraversalField(RelationScopeFingerprint.from(RelationEndpoint.subject(selector), expansion).value)
        appendTraversalField(meaning.canonicalName())
        when (val extent = budget.extent) {
            TraversalExtent.Exhaustive -> appendTraversalField("EXHAUSTIVE")
            is TraversalExtent.ThroughDepth -> {
                appendTraversalField("THROUGH_DEPTH")
                appendTraversalField(extent.maximumDepth.value.toString())
            }
        }
        when (strategy) {
            TraversalStrategy.BreadthFirst -> appendTraversalField("breadth-first")
            is TraversalStrategy.BoundedFanOut -> {
                appendTraversalField("bounded-fan-out")
                appendTraversalField(strategy.maximumEdgesPerNode.value.toString())
            }
        }
        // A declared walk keeps the identity it had before dispatch existed.
        when (dispatch) {
            TraversalDispatch.DECLARED -> Unit
            TraversalDispatch.THROUGH_SUPERS -> appendTraversalField("through-supers")
        }
    }
    val digest = MessageDigest.getInstance("SHA-256").digest(canonical.toByteArray(StandardCharsets.UTF_8))
    return TraversalIdentityFingerprint(
        digest.joinToString(separator = "") { byte ->
            (byte.toInt() and 0xff).toString(16).padStart(2, '0')
        }
    )
}

internal fun TraversalDispatch.expansionMeanings(meaning: RelationMeaning): List<RelationMeaning> =
    when (this) {
        TraversalDispatch.DECLARED -> listOf(meaning)
        TraversalDispatch.THROUGH_SUPERS -> listOf(meaning, RelationMeaning.Supers)
    }

internal fun RelationMeaning.canonicalName(): String =
    when (this) {
        RelationMeaning.References -> "references"
        RelationMeaning.Callers -> "callers"
        RelationMeaning.Callees -> "callees"
        RelationMeaning.Implementations -> "implementations"
        RelationMeaning.Inheritors -> "inheritors"
        RelationMeaning.Overrides -> "overrides"
        RelationMeaning.Supers -> "supers"
        RelationMeaning.TypeUses -> "type-uses"
    }

internal fun StringBuilder.appendTraversalField(value: String) {
    append(value.toByteArray(StandardCharsets.UTF_8).size)
    append(':')
    append(value)
}
