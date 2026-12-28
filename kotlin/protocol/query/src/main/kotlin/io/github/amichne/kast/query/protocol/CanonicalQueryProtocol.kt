package io.github.amichne.kast.query.protocol

import io.github.amichne.kast.kernel.*
import io.github.amichne.kast.protocol.contract.*
import io.github.amichne.kast.query.contract.*
import io.github.amichne.kast.query.protocol.QueryInitialReservation.PRESENTATION
import io.github.amichne.kast.relation.contract.ValueProducerSeedCompilerPort
import io.github.amichne.kast.workspace.contract.*
import java.util.Collections

/** Public query admission and projection around the in-process typed evaluator. */
class CanonicalQueryProtocol(
    private val operations: QueryOperations,
    private val authority: QueryReferenceAuthority,
    private val state: QueryStateStore = QueryStateStore(),
    private val publication: QueryExecutionPublication = QueryExecutionPublication.Immediate,
    private val producerSeeds: ValueProducerSeedCompilerPort = UnavailableValueProducerSeeds,
    private val retentionObservation: QueryResultRetentionObservation = QueryResultRetentionObservation.None,
    peerSiteAdmissions: List<QueryImpactPeerSiteAdmission> = emptyList(),
) {
    private val peerSiteAdmissions = Collections.unmodifiableList(peerSiteAdmissions.toList())
    private val plans =
        QueryRunPlanAdmission(
            state = state,
            authority = authority,
            producerSeeds = producerSeeds,
            peerSiteAdmissions = this.peerSiteAdmissions,
        )
    private val pagePublication = QueryPagePublication(state, publication)
    private val projection = QueryOutcomeProjection(authority, state)

    /** Completes one admitted question under one budget; retained reads and output continuation do no semantic work. */
    suspend fun execute(
        request: QueryRunRequest,
        lease: SemanticReadAuthority,
        budget: QueryBudget,
        policy: QueryInvocationPolicy,
    ): QueryPublishedPage {
        when (val admission = automaticOutputAdmission(request)) {
            is Refinement.Refined -> Unit
            is Refinement.Rejected -> return OperationOutcome.Rejected(admission.failure)
        }
        if (request is QueryRunRequest.Resume && request.continuation is QueryExecutionContinuation.Pipeline)
            return rejected(QueryExecutionRejectionDocument.REQUEST_REJECTED)
        if (request !is QueryRunRequest.Run) return executePage(request, lease, budget)
        val meter = QueryInvocationMeter(budget, policy.nanoTime)
        return state.withInputOwner(request, lease) {
            executeRun(request, QueryRunInvocation(lease, policy, it), meter)
        }
    }

    private suspend fun executeRun(
        request: QueryRunRequest.Run,
        invocation: QueryRunInvocation,
        meter: QueryInvocationMeter,
    ): QueryPublishedPage {
        val inputs =
            when (val resolved = inputResolution(invocation, meter).resolve(request)) {
                is Refinement.Refined -> resolved.value
                is Refinement.Rejected -> return OperationOutcome.Rejected(resolved.failure)
            }
        return when (val remaining = meter.remaining()) {
            is Refinement.Refined -> executeResolved(inputs, remaining.value, invocation)
            is Refinement.Rejected -> OperationOutcome.Rejected(remaining.failure)
        }
    }

    /** Reads the pages with the resolved [inputs], and answers in the terms of the run that the caller wrote. */
    private suspend fun executeResolved(
        inputs: ResolvedQueryInputs,
        budget: QueryBudget,
        invocation: QueryRunInvocation,
    ): QueryPublishedPage {
        val run = inputs.run
        val lease = invocation.lease
        val semanticRequest =
            if (run.output is QueryOutputDocument.ImpactWitness)
                run.copy(from = inputs.source, output = QueryOutputDocument.ValuePaths)
            else run.copy(from = inputs.source)
        return try {
            val accumulated =
                when (
                    val execution =
                        accumulate(
                            request = semanticRequest,
                            subqueries = inputs.subqueries,
                            budget = budget,
                            invocation = invocation,
                        )
                ) {
                    is Refinement.Refined -> execution.value
                    is Refinement.Rejected -> return OperationOutcome.Rejected(execution.failure)
                }
            when (val acquired = state.acquireInitial(lease, executionMode = run.executionMode)) {
                is QueryInitialAcquisition.Acquired -> {
                    state.finishInvocation(
                        invocation.publication,
                        accumulated.issuedProgress?.continuationToken as? QueryExecutionContinuation.Pipeline,
                        acquired.claim,
                    )
                    pagePublication.execute(acquired.claim) {
                        QueryInvocationProjection(authority, state, retentionObservation)
                            .project(
                                request = run,
                                lease = lease,
                                accumulated = accumulated,
                                policy = invocation.policy,
                                owner = acquired.claim,
                            )
                    }
                }
                QueryInitialAcquisition.Unavailable ->
                    rejected(QueryExecutionRejectionDocument.CONTINUATION_UNAVAILABLE)
                QueryInitialAcquisition.CapacityExceeded ->
                    rejected(QueryExecutionRejectionDocument.CONTINUATION_CAPACITY_EXCEEDED)
            }
        } finally {
            state.finishInvocation(invocation.publication, null)
        }
    }

    private fun inputResolution(run: QueryRunInvocation, meter: QueryInvocationMeter) =
        QueryInvocationReads(state = state, plans = plans, run = run, meter = meter, pages = ::accumulate)
            .resolution(authority)

    private suspend fun accumulate(
        request: QueryRunRequest.Run,
        subqueries: QuerySubqueryAnswers,
        budget: QueryBudget,
        invocation: QueryRunInvocation,
    ): Refinement<AccumulatedSymbolQuery, QueryRunRejection> {
        val recording = QueryInvocationExecution(operations)
        val pages =
            CanonicalQueryProtocol(
                operations = recording,
                authority = authority,
                state = state,
                publication = invocation.publication,
                producerSeeds = producerSeeds,
                peerSiteAdmissions = peerSiteAdmissions,
            )
        return AutomaticSymbolQueryRunner(state, invocation.lease, invocation.policy) { action, remaining ->
                recording.page(remaining) {
                    pages.executePage(
                        request = action,
                        lease = invocation.lease,
                        budget = remaining,
                        inputs = QueryPageStart.Initial(subqueries, invocation.inputs),
                    )
                }
            }
            .run(request, budget)
    }

    internal suspend fun executePage(
        request: QueryRunRequest,
        lease: SemanticReadAuthority,
        budget: QueryBudget,
        inputs: QueryPageStart.Initial = QueryPageStart.Initial(QuerySubqueryAnswers.None, QueryInputOwner.FirstPage),
    ): OperationOutcome<QueryRunResult, QueryRunQualification, QueryRunRejection> =
        when (request) {
            is QueryRunRequest.Run ->
                when (
                    val acquired =
                        state.acquireInitial(
                            lease,
                            request.resultInputs().map { it.reference }.toSet(),
                            request.executionMode,
                        )
                ) {
                    is QueryInitialAcquisition.Acquired ->
                        executeOwned(
                            request = request,
                            start = inputs,
                            claim = acquired.claim,
                            lease = lease,
                            budget = budget,
                        )
                    QueryInitialAcquisition.Unavailable ->
                        rejected(QueryExecutionRejectionDocument.CONTINUATION_UNAVAILABLE)
                    QueryInitialAcquisition.CapacityExceeded ->
                        rejected(QueryExecutionRejectionDocument.CONTINUATION_CAPACITY_EXCEEDED)
                }
            is QueryRunRequest.Resume ->
                when (val continuation = request.continuation) {
                    is QueryExecutionContinuation.Pipeline -> executeCheckpoint(continuation, lease, budget)
                    is QueryExecutionContinuation.Output -> executeOutput(continuation, lease, budget)
                }
            is QueryRunRequest.ReadResult ->
                when (val acquired = state.acquireInitial(lease, setOf(request.result), reservation = PRESENTATION)) {
                    is QueryInitialAcquisition.Acquired ->
                        pagePublication.execute(acquired.claim) {
                            projection.readRetained(request, lease, acquired.claim, budget.outputResults)
                        }
                    QueryInitialAcquisition.Unavailable ->
                        rejected(QueryExecutionRejectionDocument.CONTINUATION_UNAVAILABLE)
                    QueryInitialAcquisition.CapacityExceeded ->
                        rejected(QueryExecutionRejectionDocument.CONTINUATION_CAPACITY_EXCEEDED)
                }
        }

    private suspend fun executeCheckpoint(
        token: QueryExecutionContinuation.Pipeline,
        lease: SemanticReadAuthority,
        budget: QueryBudget,
    ): OperationOutcome<QueryRunResult, QueryRunQualification, QueryRunRejection> =
        when (
            val acquired =
                state.acquireCheckpoint(
                    token = token,
                    lease = lease,
                    maximumPageBytes = budget.returnedBytes.value,
                    invocation = publication as? QueryInvocationPublication,
                )
        ) {
            is QueryCheckpointAcquisition.Published -> pagePublication.execute(acquired.claim) { acquired.page }
            QueryCheckpointAcquisition.InUse -> rejected(QueryExecutionRejectionDocument.CONTINUATION_IN_USE)
            QueryCheckpointAcquisition.Unavailable -> rejected(QueryExecutionRejectionDocument.CONTINUATION_UNAVAILABLE)
            QueryCheckpointAcquisition.Mismatch -> rejected(QueryExecutionRejectionDocument.CONTINUATION_MISMATCH)
            QueryCheckpointAcquisition.CapacityExceeded ->
                rejected(QueryExecutionRejectionDocument.CONTINUATION_CAPACITY_EXCEEDED)
            is QueryCheckpointAcquisition.Rejected -> rejected(acquired.cause.rejection)
            is QueryCheckpointAcquisition.Acquired ->
                executeOwned(
                    request = acquired.request,
                    start = QueryPageStart.Restored(acquired.checkpoint),
                    claim = acquired.claim,
                    lease = lease,
                    budget = budget,
                )
        }

    private suspend fun executeOutput(
        token: QueryExecutionContinuation.Output,
        lease: SemanticReadAuthority,
        budget: QueryBudget,
    ): QueryPublishedPage =
        when (val acquired = state.acquireOutput(token, lease, budget.returnedBytes.value)) {
            is QueryOutputAcquisition.Acquired -> pagePublication.execute(acquired.claim) { acquired.page }
            is QueryOutputAcquisition.Published -> pagePublication.execute(acquired.claim) { acquired.page }
            QueryOutputAcquisition.InUse -> rejected(QueryExecutionRejectionDocument.CONTINUATION_IN_USE)
            QueryOutputAcquisition.Unavailable -> rejected(QueryExecutionRejectionDocument.CONTINUATION_UNAVAILABLE)
            QueryOutputAcquisition.Mismatch -> rejected(QueryExecutionRejectionDocument.CONTINUATION_MISMATCH)
            QueryOutputAcquisition.CapacityExceeded ->
                rejected(QueryExecutionRejectionDocument.CONTINUATION_CAPACITY_EXCEEDED)
            is QueryOutputAcquisition.Rejected -> rejected(acquired.cause.rejection)
        }

    private suspend fun executeOwned(
        request: QueryRunRequest.Run,
        start: QueryPageStart,
        claim: QueryExecutionClaim,
        lease: SemanticReadAuthority,
        budget: QueryBudget,
    ): QueryPublishedPage {
        return pagePublication.execute(claim) {
            executeAdmitted(
                request = request,
                lease = lease,
                budget = budget,
                start = start,
                publicationOwner = claim,
            )
        }
    }

    private suspend fun executeAdmitted(
        request: QueryRunRequest.Run,
        lease: SemanticReadAuthority,
        budget: QueryBudget,
        start: QueryPageStart,
        publicationOwner: QueryExecutionClaim,
    ): OperationOutcome<QueryRunResult, QueryRunQualification, QueryRunRejection> {
        val acquired =
            when (
                val admission =
                    when (start) {
                        is QueryPageStart.Initial ->
                            plans.admit(
                                request = request,
                                subqueries = start.subqueries,
                                lease = lease,
                                owner = start.owner.forPage(publicationOwner),
                                budget = budget,
                            )
                        is QueryPageStart.Restored ->
                            Refinement.Refined(QueryPlanAcquisition(start.checkpoint.plan, 0L))
                    }
            ) {
                is Refinement.Refined -> admission.value
                is Refinement.Rejected -> return OperationOutcome.Rejected(admission.failure)
            }
        val resources =
            when (val remaining = authority.remainingResources(budget, acquired.examinedWork)) {
                is Refinement.Refined -> remaining.value
                is Refinement.Rejected -> return OperationOutcome.Rejected(remaining.failure)
            }
        val execution =
            when (
                val admitted =
                    QueryExecutionRequest.create(
                        plan = acquired.plan,
                        lease = lease,
                        budget = if (resources == budget.resources) budget else budget.copy(resources = resources),
                        checkpoint = start.checkpoint,
                        acceptedCompleteness = request.acceptedCompleteness.domain(),
                    )
            ) {
                is Refinement.Refined -> admitted.value
                is Refinement.Rejected ->
                    return OperationOutcome.Rejected(
                        QueryRunRejection.ExecutionRejected(QueryExecutionRejectionDocument.REQUEST_REJECTED)
                    )
            }
        return projection.projectExecution(request, lease, operations.run(execution), publicationOwner)
    }
}

/** The authority, the policy, the retained inputs and the one publication of the pages that answer a run. */
private class QueryRunInvocation(
    val lease: SemanticReadAuthority,
    val policy: QueryInvocationPolicy,
    val inputs: QueryInputOwner,
) {
    val publication = QueryInvocationPublication()
}

/** Admits and reads the inputs of one run. Each read is its own invocation under the owner of the [run]. */
private class QueryInvocationReads(
    private val state: QueryStateStore,
    private val plans: QueryRunPlanAdmission,
    private val run: QueryRunInvocation,
    private val meter: QueryInvocationMeter,
    private val pages: QueryInvocationPages,
) : QueryInputReads {
    fun resolution(authority: QueryReferenceAuthority) =
        QueryInputResolution(
            state = state,
            authority = authority,
            lease = run.lease,
            owner = run.inputs,
            meter = meter,
            reads = this,
        )

    override suspend fun admit(request: QueryRunRequest.Run, subqueries: QuerySubqueryAnswers) =
        plans.admit(
            request = request,
            subqueries = subqueries,
            lease = run.lease,
            owner = run.inputs,
            budget = meter.allowance,
        )

    override suspend fun read(
        request: QueryRunRequest.Run,
        subqueries: QuerySubqueryAnswers,
        budget: QueryBudget,
    ): Refinement<AccumulatedSymbolQuery, QueryRunRejection> {
        val invocation = QueryRunInvocation(run.lease, run.policy, run.inputs)
        return try {
            pages.read(request = request, subqueries = subqueries, budget = budget, invocation = invocation)
        } finally {
            state.finishInvocation(invocation.publication, null)
        }
    }
}

private fun interface QueryInvocationPages {
    suspend fun read(
        request: QueryRunRequest.Run,
        subqueries: QuerySubqueryAnswers,
        budget: QueryBudget,
        invocation: QueryRunInvocation,
    ): Refinement<AccumulatedSymbolQuery, QueryRunRejection>
}

/** A page starts from the inputs of its run, or from a checkpoint whose plan already holds them. */
internal sealed interface QueryPageStart {
    val checkpoint: QueryCheckpoint?

    class Initial(val subqueries: QuerySubqueryAnswers, val owner: QueryInputOwner) : QueryPageStart {
        override val checkpoint = null
    }

    class Restored(override val checkpoint: QueryCheckpoint) : QueryPageStart
}

private fun rejected(reason: QueryExecutionRejectionDocument): OperationOutcome.Rejected<QueryRunRejection> =
    OperationOutcome.Rejected(QueryRunRejection.ExecutionRejected(reason))
