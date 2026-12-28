package io.github.amichne.kast.runtime.hosted

import io.github.amichne.kast.kernel.OperationOutcome
import io.github.amichne.kast.protocol.contract.BoundedProtocolList
import io.github.amichne.kast.protocol.contract.CallbackEvidenceClassDocument
import io.github.amichne.kast.protocol.contract.CallbackInPlaceProofDocument
import io.github.amichne.kast.protocol.contract.QueryAcceptedCompletenessDocument
import io.github.amichne.kast.protocol.contract.QueryCallbackFlowCauseDocument
import io.github.amichne.kast.protocol.contract.QueryCallbackGraphCauseDocument
import io.github.amichne.kast.protocol.contract.QueryCallbackObservationOrigin
import io.github.amichne.kast.protocol.contract.QueryExecutionRejectionDocument
import io.github.amichne.kast.protocol.contract.QueryFromDocument
import io.github.amichne.kast.protocol.contract.QueryJoinModeDocument
import io.github.amichne.kast.protocol.contract.QueryResultItemDocument
import io.github.amichne.kast.protocol.contract.QueryResultRetention
import io.github.amichne.kast.protocol.contract.QueryRetentionModeDocument
import io.github.amichne.kast.protocol.contract.QueryRunRejection
import io.github.amichne.kast.protocol.contract.QueryRunRequest
import io.github.amichne.kast.protocol.contract.QueryRunResult
import io.github.amichne.kast.protocol.contract.QueryStepDocument
import io.github.amichne.kast.protocol.contract.RelationCallerAttributionDocument
import io.github.amichne.kast.protocol.contract.RelationKindDocument
import io.github.amichne.kast.query.protocol.CanonicalQueryProtocol
import io.github.amichne.kast.query.protocol.QueryPublishedPage
import io.github.amichne.kast.runtime.hosted.NativeDeclaredEffectQuery.budget
import io.github.amichne.kast.runtime.hosted.NativeDeclaredEffectQuery.policy
import io.github.amichne.kast.runtime.hosted.NativeDeclaredEffectQuery.request
import kotlinx.coroutines.runBlocking

/**
 * Real compiler reads of `proof.target`, which a lambda in `consumer` calls. Each case states what the answer proves.
 */
// JUnit must discover the concrete cases only, never this fixture as an empty test class.
@Suppress("AbstractClassCanBeConcreteClass")
internal abstract class NativeLambdaCompletenessFixtureTest : NativeDeclaredEffectSetFixtureTest() {
    protected fun assertUnproven(source: String, query: QueryRunRequest.Run = request()): Unit = runBlocking {
        val failure = assertCallbackGraphUnproven(fixture(source), query).callbackGraphFailure
        assertEquals(QueryCallbackObservationOrigin.RELATION, failure?.origin)
        assertEquals(UNSUPPORTED_SUPPLY, failure?.cause)
    }

    /** A complete answer has exactly [rows]: the name of each related declaration, with why its edge holds. */
    protected fun assertComplete(
        source: String,
        query: QueryRunRequest,
        vararg rows: Pair<String, RelationCallerAttributionDocument>,
    ): Unit = runBlocking {
        val fixture = fixture(source)
        assertEquals(rows.toSet(), completeResult(fixture.protocol().run(fixture, query)).rows())
    }

    protected fun QueryRunResult.rows(): Set<Pair<String, RelationCallerAttributionDocument>> =
        items.values
            .map { it as QueryResultItemDocument.ExactSymbol }
            .flatMap { row -> row.connections.values.map { checkNotNull(row.name).value to it.attribution } }
            .toSet()

    protected fun completeResult(outcome: QueryPublishedPage): QueryRunResult {
        assertTrue("Expected a complete answer, received $outcome", outcome is OperationOutcome.Complete)
        return (outcome as OperationOutcome.Complete).evidence.payload
    }

    protected fun assertRefusedAsARightInput(
        fixture: NativeScopedTraceFixture,
        answer: QueryRunRequest.Run,
    ): Unit = runBlocking {
        val protocol = fixture.protocol()
        val result = partialResult(protocol.run(fixture, answer.copy(retention = QueryRetentionModeDocument.RETAIN)))
        val right = QueryFromDocument.Result((result.retention as QueryResultRetention.Retained).reference)
        val steps =
            listOf(QueryStepDocument.Difference(right), QueryStepDocument.Join(QueryJoinModeDocument.Anti, right))
        for (step in steps) for (accepted in QueryAcceptedCompletenessDocument.entries) {
            val query =
                request()
                    .copy(
                        steps = BoundedProtocolList.create(listOf<QueryStepDocument>(step)).traceRefined(),
                        acceptedCompleteness = accepted,
                    )
            val outcome = protocol.run(fixture, query)
            assertEquals(
                "$step accepted the answer when the run accepts $accepted: $outcome",
                QueryRunRejection.ExecutionRejected(QueryExecutionRejectionDocument.RIGHT_INPUT_INCOMPLETE),
                (outcome as? OperationOutcome.Rejected)?.reason,
            )
        }
    }

    protected suspend fun CanonicalQueryProtocol.run(
        fixture: NativeScopedTraceFixture,
        query: QueryRunRequest,
    ): QueryPublishedPage = execute(request = query, lease = fixture.lease, budget = budget, policy = policy)

    /** The CALLEES query of the declaration [name], in the scope of the CALLERS query. */
    protected fun callees(name: String): QueryRunRequest.Run {
        val run = request(name = name)
        val related = run.steps.values.single() as QueryStepDocument.Related
        val step: QueryStepDocument = QueryStepDocument.Related(RelationKindDocument.CALLEES, related.expansionScope)
        return run.copy(steps = BoundedProtocolList.create(listOf(step)).traceRefined())
    }

    /** The CALLEES walk from the declaration [name], in the scope of the one-hop query. */
    protected fun calleesWalk(name: String): QueryRunRequest.Run {
        val run = callees(name)
        val related = run.steps.values.single() as QueryStepDocument.Related
        val walk: QueryStepDocument =
            QueryStepDocument.Walk(RelationKindDocument.CALLEES, expansionScope = related.expansionScope)
        return run.copy(steps = BoundedProtocolList.create(listOf(walk)).traceRefined())
    }

    protected fun partial(): QueryRunRequest.Run =
        request().copy(acceptedCompleteness = QueryAcceptedCompletenessDocument.PARTIAL)

    protected fun partialResult(outcome: QueryPublishedPage): QueryRunResult {
        assertTrue("Expected a partial answer, received $outcome", outcome is OperationOutcome.Qualified)
        return (outcome as OperationOutcome.Qualified).evidence.payload
    }

    protected fun fixture(source: String): NativeScopedTraceFixture =
        prepare(
            listOf(
                "Targets.kt" to "package proof\nfun target() = 1\n",
                "Suppliers.kt" to "package consumer\n$source",
            ),
            "stdlib-run-catching.json",
        )

    protected companion object {
        val LEXICAL = RelationCallerAttributionDocument.Lexical
        val IN_PLACE =
            RelationCallerAttributionDocument.CallbackInPlace(
                CallbackInPlaceProofDocument.CompilerScan,
                CallbackEvidenceClassDocument.SCANNED_BODY,
            )
        val UNSUPPORTED_SUPPLY =
            QueryCallbackGraphCauseDocument.Unavailable(QueryCallbackFlowCauseDocument.UNSUPPORTED_CALLBACK_SUPPLY)
    }
}
