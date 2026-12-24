package io.github.amichne.kast.query.service

import io.github.amichne.kast.kernel.Refinement
import io.github.amichne.kast.query.contract.QueryAcceptedCompleteness
import io.github.amichne.kast.query.contract.QueryCheckpoint
import io.github.amichne.kast.query.contract.QueryContinuationState
import io.github.amichne.kast.query.contract.QueryExecutionRequest
import io.github.amichne.kast.query.contract.QueryExecutionResult
import io.github.amichne.kast.query.contract.QueryStepSyntax
import io.github.amichne.kast.query.contract.QueryTerminalReason
import io.github.amichne.kast.relation.contract.ConventionSearchGap
import io.github.amichne.kast.relation.contract.RelationAcceptedCompleteness
import io.github.amichne.kast.relation.contract.RelationBatch
import io.github.amichne.kast.relation.contract.RelationByteCount
import io.github.amichne.kast.relation.contract.RelationCompilation
import io.github.amichne.kast.relation.contract.RelationLimitation
import io.github.amichne.kast.relation.contract.RelationMeaning
import io.github.amichne.kast.relation.contract.RelationOmissionCause
import io.github.amichne.kast.relation.contract.RelationOmissionEvidence
import io.github.amichne.kast.relation.contract.RelationOmissionMeasurement
import io.github.amichne.kast.relation.contract.RelationOmissionSamples
import io.github.amichne.kast.relation.contract.RelationOperations
import io.github.amichne.kast.relation.contract.RelationReadResult
import io.github.amichne.kast.relation.contract.RelationRequest
import io.github.amichne.kast.relation.contract.RelationResultCount
import io.github.amichne.kast.relation.contract.RelationWorkCount
import io.github.amichne.kast.symbol.contract.SymbolDescription
import io.github.amichne.kast.symbol.contract.SymbolDescriptionResult
import io.github.amichne.kast.workspace.contract.assumedImported
import kotlinx.coroutines.test.runTest
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertInstanceOf
import org.junit.jupiter.api.Test

/** A complete-only query that a hop knows to be partial before its read stops, and keeps the cause of the gap. */
class QueryKnownPartialRefusalTest {
    private val fixture = QueryServiceTest()
    private val seed = fixture.selector(fixture.selection())
    private val cause = RelationOmissionCause.ConventionSearch(ConventionSearchGap.CompiledDeclaration)
    private val gap = RelationLimitation.PROVIDER_INCOMPLETE to cause
    private val unresolved = RelationLimitation.UNRESOLVED_TARGET to RelationOmissionCause.Unattributed

    @Test
    fun `a complete-only query stops at a hop that refuses before its read and keeps the cause`() = runTest {
        val accepted = mutableListOf<RelationAcceptedCompleteness>()
        val execution = service(accepted).run(request(QueryAcceptedCompleteness.COMPLETE))

        assertEquals(listOf(RelationAcceptedCompleteness.COMPLETE), accepted)
        val qualified = assertInstanceOf(QueryExecutionResult.Qualified::class.java, execution)
        assertEquals(
            QueryContinuationState.Terminal(QueryTerminalReason.COMPLETENESS_KNOWN_PARTIAL),
            qualified.continuation,
        )
        assertEquals(emptyList<Any>(), qualified.result.symbolRows())
        assertEquals(listOf(cause), qualified.result.omissions.map { it.evidence.cause })
    }

    @Test
    fun `a query that accepts a partial answer reads the hop and keeps its stop reasons`() = runTest {
        val accepted = mutableListOf<RelationAcceptedCompleteness>()
        val execution = service(accepted).run(request(QueryAcceptedCompleteness.PARTIAL))

        assertEquals(listOf(RelationAcceptedCompleteness.PARTIAL), accepted)
        val qualified = assertInstanceOf(QueryExecutionResult.Qualified::class.java, execution)
        assertEquals(QueryContinuationState.Terminal(QueryTerminalReason.UPSTREAM_INCOMPLETE), qualified.continuation)
        assertEquals(listOf(cause), qualified.result.omissions.map { it.evidence.cause })
    }

    /** A page that stops before every omission of a refusal is delivered keeps the rest for the next page. */
    @Test
    fun `a refusal whose omissions pass the page delivers every omission before it ends`() = runTest {
        val accepted = mutableListOf<RelationAcceptedCompleteness>()
        val service = service(accepted, listOf(unresolved, gap))
        val first = service.run(request(QueryAcceptedCompleteness.COMPLETE, resultLimit = 1))

        val page = assertInstanceOf(QueryExecutionResult.Qualified::class.java, first)
        val resumable = assertInstanceOf(QueryContinuationState.Resumable::class.java, page.continuation)
        val last = service.run(request(QueryAcceptedCompleteness.COMPLETE, resultLimit = 1, resumable.checkpoint))
        val final = assertInstanceOf(QueryExecutionResult.Qualified::class.java, last)

        assertEquals(
            QueryContinuationState.Terminal(QueryTerminalReason.COMPLETENESS_KNOWN_PARTIAL),
            final.continuation,
        )
        assertEquals(
            listOf(unresolved, gap),
            (page.result.omissions + final.result.omissions).map { it.evidence.reason to it.evidence.cause },
        )
        assertEquals(listOf(RelationAcceptedCompleteness.COMPLETE), accepted)
    }

    private fun request(
        completeness: QueryAcceptedCompleteness,
        resultLimit: Int = 8,
        checkpoint: QueryCheckpoint? = null,
    ): QueryExecutionRequest {
        val plan = fixture.exactReferencePlan(listOf(seed), listOf(QueryStepSyntax.Related(RelationMeaning.References)))
        val base = fixture.request(plan, 100L, resultLimit)
        return QueryExecutionRequest.create(
                plan = base.plan,
                lease = base.lease,
                budget = base.budget,
                checkpoint = checkpoint,
                acceptedCompleteness = completeness,
            )
            .refined()
    }

    /** The provider refuses a complete-only read and reads a partial one, as the native convention search does. */
    private fun service(
        accepted: MutableList<RelationAcceptedCompleteness>,
        causes: List<Pair<RelationLimitation, RelationOmissionCause>> = listOf(gap),
    ): QueryService =
        QueryService(
            fixture.discoveryEmpty(false),
            fixture.exactOperations(
                describe = { SymbolDescriptionResult.Described(SymbolDescription.from(it)) },
                resolve = { error("No discovery expected") },
            ),
            io.github.amichne.kast.source.contract.SourceReadOperations { error("No source expected") },
            RelationOperations { child ->
                accepted += child.acceptedCompleteness
                val limitations = causes.mapTo(linkedSetOf()) { (reason, _) -> reason }
                val batch = attributedBatch(child, causes)
                val qualified =
                    when (child.acceptedCompleteness) {
                        RelationAcceptedCompleteness.COMPLETE ->
                            RelationCompilation.qualifiedRefused(batch, limitations)
                        RelationAcceptedCompleteness.PARTIAL ->
                            RelationCompilation.qualifiedTerminal(batch, limitations)
                    }.refined()
                RelationReadResult.Qualified(qualified.batch, qualified.coverage, assumedImported)
            },
            unexpectedQueryTraversal(),
            queryTestTraversalCeiling(),
            clock = QueryNanoClock { 0L },
        )

    private fun attributedBatch(
        request: RelationRequest,
        causes: List<Pair<RelationLimitation, RelationOmissionCause>>,
    ): RelationBatch {
        val omissions = causes.map { (reason, cause) ->
            RelationOmissionEvidence.fromObservedPage(
                    request.providerCursor.provider,
                    reason,
                    RelationOmissionMeasurement.UnmeasuredOnPage,
                    RelationOmissionSamples.Empty,
                    cause,
                )
                .refined()
        }
        return RelationBatch.create(
                request,
                emptyList(),
                RelationByteCount.parse(0L).refined(),
                RelationWorkCount.parse(0L).refined(),
                RelationResultCount.parse(0).refined(),
            )
            .refined()
            .withOmissions(omissions)
            .refined()
    }

    private fun <Value, Failure> Refinement<Value, Failure>.refined(): Value =
        when (this) {
            is Refinement.Refined -> value
            is Refinement.Rejected -> error("Invalid fixture: $failure")
        }
}
