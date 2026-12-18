package io.github.amichne.kast.query.protocol

import io.github.amichne.kast.kernel.ElapsedTimeLimitMillis
import io.github.amichne.kast.kernel.OperationOutcome
import io.github.amichne.kast.kernel.Refinement
import io.github.amichne.kast.kernel.ResourceBudget
import io.github.amichne.kast.kernel.ResultLimit
import io.github.amichne.kast.kernel.WorkUnitLimit
import io.github.amichne.kast.protocol.contract.BoundedProtocolList
import io.github.amichne.kast.protocol.contract.ProtocolText
import io.github.amichne.kast.protocol.contract.QueryAcceptedCompletenessDocument
import io.github.amichne.kast.protocol.contract.QueryDeclarationKindDocument
import io.github.amichne.kast.protocol.contract.QueryDiscoveryDocument
import io.github.amichne.kast.protocol.contract.QueryExecutionBudgetDocument
import io.github.amichne.kast.protocol.contract.QueryExecutionDocument
import io.github.amichne.kast.protocol.contract.QueryExecutionKindDocument
import io.github.amichne.kast.protocol.contract.QueryExecutionRejectionDocument
import io.github.amichne.kast.protocol.contract.QueryFromDocument
import io.github.amichne.kast.protocol.contract.QueryJoinModeDocument
import io.github.amichne.kast.protocol.contract.QueryMatchDocument
import io.github.amichne.kast.protocol.contract.QueryOutputDocument
import io.github.amichne.kast.protocol.contract.QueryResultReference
import io.github.amichne.kast.protocol.contract.QueryResultRetention
import io.github.amichne.kast.protocol.contract.QueryRetentionModeDocument
import io.github.amichne.kast.protocol.contract.QueryRunRejection
import io.github.amichne.kast.protocol.contract.QueryRunRequest
import io.github.amichne.kast.protocol.contract.QueryScopeDocument
import io.github.amichne.kast.protocol.contract.QueryStepDocument
import io.github.amichne.kast.query.contract.QueryBudget
import io.github.amichne.kast.query.contract.QueryByteLimit
import io.github.amichne.kast.query.contract.QueryContinuationState
import io.github.amichne.kast.query.contract.QueryCount
import io.github.amichne.kast.query.contract.QueryCoverage
import io.github.amichne.kast.query.contract.QueryExecutionResult
import io.github.amichne.kast.query.contract.QueryLimitation
import io.github.amichne.kast.query.contract.QueryOperations
import io.github.amichne.kast.query.contract.QueryRelationOmission
import io.github.amichne.kast.query.contract.QueryResult
import io.github.amichne.kast.query.contract.QueryRetainedResult
import io.github.amichne.kast.query.contract.QueryRows
import io.github.amichne.kast.query.contract.QuerySymbol
import io.github.amichne.kast.query.contract.QueryTerminalReason
import io.github.amichne.kast.relation.contract.RelationLimitation
import io.github.amichne.kast.relation.contract.RelationMeaning
import io.github.amichne.kast.relation.contract.RelationOmissionEvidence
import io.github.amichne.kast.relation.contract.RelationProviderKind
import io.github.amichne.kast.symbol.contract.SymbolDescription
import kotlinx.coroutines.test.runTest
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertInstanceOf
import org.junit.jupiter.api.Nested
import org.junit.jupiter.api.Test

/**
 * A retained result whose completion is unproven never satisfies a complete-only proof or a set step's right input,
 * also when the run accepts a partial answer.
 */
class QueryUnprovenRetainedStrictnessTest {
    private val fixture = RelationPagingFixture.published()
    private val other = RelationPagingFixture(fixture.authority, "other")
    private val store = QueryStateStore()
    private val budget =
        QueryBudget(
            ResourceBudget(
                ResultLimit.parse(10).refined(),
                WorkUnitLimit.parse(100).refined(),
                ElapsedTimeLimitMillis.parse(1000).refined(),
            ),
            QueryByteLimit.parse(10000).refined(),
        )
    private val output = QueryOutputDocument.Symbols(bounded(emptyList()))
    private val execution =
        QueryExecutionDocument(QueryExecutionKindDocument.EXHAUSTIVE, QueryExecutionBudgetDocument.INTERACTIVE)

    @Test
    fun `complete-only proof, set difference and anti join each reject every unproven retained result`() = runTest {
        for ((name, unproven) in unprovenResults()) {
            val retained = QueryRetainedResult.capture(fixture.authority, unproven).refined()
            assertInstanceOf(
                Refinement.Rejected::class.java,
                completionProof(retained, QueryCallbackCompletion.INVOCATION_GRAPH),
                "complete-only accepted $name",
            )
            val issued =
                store.issueResult(run(QueryFromDocument.Symbols(discovery())), retained) as QueryResultIssuance.Issued
            assertSetStepsReject(issued.reference, name)
        }
    }

    private suspend fun assertSetStepsReject(right: QueryResultReference, name: String) {
        val protocol =
            CanonicalQueryProtocol(
                QueryOperations { error("A step over an unproven right input must not execute") },
                CanonicalQueryReferences(),
                store,
            )
        val steps =
            listOf(
                QueryStepDocument.Difference(QueryFromDocument.Result(right)),
                QueryStepDocument.Join(QueryJoinModeDocument.Anti, QueryFromDocument.Result(right)),
            )
        for (step in steps) for (accepted in QueryAcceptedCompletenessDocument.entries) {
            val request =
                run(QueryFromDocument.Symbols(discovery()))
                    .copy(steps = bounded(listOf(step)), acceptedCompleteness = accepted)
            val rejection = protocol.executePage(request, fixture.authority, budget) as OperationOutcome.Rejected
            assertEquals(
                QueryRunRejection.ExecutionRejected(QueryExecutionRejectionDocument.RIGHT_INPUT_INCOMPLETE),
                rejection.reason,
                "$step accepted $name when the run accepts $accepted",
            )
        }
    }

    /**
     * The partial page that a run accepting a partial answer returns keeps the same strictness. A callback graph that
     * is not proven leaves the coverage complete, so only the completion proof keeps its retained rows out of a step
     * that needs a complete input.
     */
    @Nested
    internal inner class PartialAnswerPage : CompleteOnlyCallbackQueryCase() {
        @Test
        fun `a partial page never becomes the complete right input of a set difference or anti join`() = runTest {
            val script =
                Script(
                    listOf(listOf(row)),
                    resultForPage = { rows, _ ->
                        QueryResult(
                            QueryRows.Symbols.of(rows),
                            emptyList(),
                            relationObservations = listOf(observation(false)),
                        )
                    },
                )
            val protocol = CanonicalQueryProtocol(script.operations, fixture.references)
            val run =
                strict.copy(
                    retention = QueryRetentionModeDocument.RETAIN,
                    acceptedCompleteness = QueryAcceptedCompletenessDocument.PARTIAL,
                )
            val page = protocol.execute(run, fixture.authority, budget, policy()) as OperationOutcome.Qualified
            val right =
                QueryFromDocument.Result(
                    assertInstanceOf(QueryResultRetention.Retained::class.java, page.evidence.payload.retention)
                        .reference
                )
            val steps =
                listOf(
                    QueryStepDocument.Difference(right),
                    QueryStepDocument.Join(QueryJoinModeDocument.Anti, right),
                )
            for (step in steps) for (accepted in QueryAcceptedCompletenessDocument.entries) {
                val request = strict.copy(steps = bounded(listOf(step)), acceptedCompleteness = accepted)
                val rejection =
                    assertInstanceOf(
                        OperationOutcome.Rejected::class.java,
                        protocol.executePage(request, fixture.authority, budget),
                    )
                assertEquals(
                    QueryRunRejection.ExecutionRejected(QueryExecutionRejectionDocument.RIGHT_INPUT_INCOMPLETE),
                    rejection.reason,
                    "$step accepted a partial page when the run accepts $accepted",
                )
            }
            assertEquals(1, script.calls)
        }
    }

    /** A complete coverage cannot hold an omission, so an omitted answer is always partial. */
    private fun unprovenResults(): Map<String, QueryExecutionResult> {
        val rows = listOf(fixture.selector, other.selector).map { QuerySymbol(SymbolDescription.from(it), emptyList()) }
        val coverage =
            QueryCoverage.Qualified.create(
                    QueryCount.parse(rows.size).refined(),
                    setOf(QueryLimitation.entries.first()),
                )
                .refined()
        val omission =
            QueryRelationOmission.create(
                    fixture.selector,
                    RelationMeaning.Callers,
                    RelationOmissionEvidence.unmeasured(
                        RelationProviderKind.forMeaning(RelationMeaning.Callers),
                        RelationLimitation.UNRESOLVED_TARGET,
                    ),
                )
                .refined()
        return mapOf(
            "partial coverage" to
                QueryExecutionResult.Qualified(QueryResult(QueryRows.Symbols.of(rows), emptyList()), coverage),
            "an omission" to
                QueryExecutionResult.Qualified(
                    QueryResult(QueryRows.Symbols.of(rows), emptyList(), omissions = listOf(omission)),
                    coverage,
                ),
            "a refusal before the read" to
                QueryExecutionResult.Qualified(
                    QueryResult(QueryRows.Symbols.of(emptyList()), emptyList(), omissions = listOf(omission)),
                    coverage,
                    QueryContinuationState.Terminal(QueryTerminalReason.COMPLETENESS_KNOWN_PARTIAL),
                ),
        )
    }

    private fun run(from: QueryFromDocument) = QueryRunRequest.Run(from, bounded(emptyList()), output, execution)

    private fun discovery() =
        QueryDiscoveryDocument(
            QueryMatchDocument.All,
            QueryScopeDocument(bounded(listOf(ProtocolText.parse("main").refined())), null, null),
            bounded(listOf(QueryDeclarationKindDocument.CLASS)),
        )
}

private fun <Value> bounded(values: List<Value>) = BoundedProtocolList.create(values).refined()

private fun <Value, Failure> Refinement<Value, Failure>.refined(): Value =
    when (this) {
        is Refinement.Refined -> value
        is Refinement.Rejected -> error(failure.toString())
    }
