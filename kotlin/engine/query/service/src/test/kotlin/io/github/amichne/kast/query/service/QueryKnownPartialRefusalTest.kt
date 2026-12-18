package io.github.amichne.kast.query.service

import io.github.amichne.kast.kernel.Refinement
import io.github.amichne.kast.query.contract.QueryAcceptedCompleteness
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
import kotlinx.coroutines.test.runTest
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertInstanceOf
import org.junit.jupiter.api.Test

/** A complete-only query that a hop knows to be partial before its read stops, and keeps the cause of the gap. */
class QueryKnownPartialRefusalTest {
    private val fixture = QueryServiceTest()
    private val seed = fixture.selector(fixture.selection())
    private val cause = RelationOmissionCause.ConventionSearch(ConventionSearchGap.CompiledDeclaration)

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

    private fun request(completeness: QueryAcceptedCompleteness): QueryExecutionRequest {
        val plan = fixture.exactReferencePlan(listOf(seed), listOf(QueryStepSyntax.Related(RelationMeaning.References)))
        val base = fixture.request(plan, 100L)
        return QueryExecutionRequest.create(
                plan = base.plan,
                lease = base.lease,
                budget = base.budget,
                acceptedCompleteness = completeness,
            )
            .refined()
    }

    /** The provider refuses a complete-only read and reads a partial one, as the native convention search does. */
    private fun service(accepted: MutableList<RelationAcceptedCompleteness>): QueryService =
        QueryService(
            fixture.discoveryEmpty(false),
            fixture.exactOperations(
                describe = { SymbolDescriptionResult.Described(SymbolDescription.from(it)) },
                resolve = { error("No discovery expected") },
            ),
            io.github.amichne.kast.source.contract.SourceReadOperations { error("No source expected") },
            RelationOperations { child ->
                accepted += child.acceptedCompleteness
                val limitations = setOf(RelationLimitation.PROVIDER_INCOMPLETE)
                val batch = attributedBatch(child)
                val qualified =
                    when (child.acceptedCompleteness) {
                        RelationAcceptedCompleteness.COMPLETE ->
                            RelationCompilation.qualifiedRefused(batch, limitations)
                        RelationAcceptedCompleteness.PARTIAL ->
                            RelationCompilation.qualifiedTerminal(batch, limitations)
                    }.refined()
                RelationReadResult.Qualified(qualified.batch, qualified.coverage)
            },
            unexpectedQueryTraversal(),
            queryTestTraversalCeiling(),
            clock = QueryNanoClock { 0L },
        )

    private fun attributedBatch(request: RelationRequest): RelationBatch {
        val omission =
            RelationOmissionEvidence.fromObservedPage(
                    request.providerCursor.provider,
                    RelationLimitation.PROVIDER_INCOMPLETE,
                    RelationOmissionMeasurement.UnmeasuredOnPage,
                    RelationOmissionSamples.Empty,
                    cause,
                )
                .refined()
        return RelationBatch.create(
                request,
                emptyList(),
                RelationByteCount.parse(0L).refined(),
                RelationWorkCount.parse(0L).refined(),
                RelationResultCount.parse(0).refined(),
            )
            .refined()
            .withOmissions(listOf(omission))
            .refined()
    }

    private fun <Value, Failure> Refinement<Value, Failure>.refined(): Value =
        when (this) {
            is Refinement.Refined -> value
            is Refinement.Rejected -> error("Invalid fixture: $failure")
        }
}
