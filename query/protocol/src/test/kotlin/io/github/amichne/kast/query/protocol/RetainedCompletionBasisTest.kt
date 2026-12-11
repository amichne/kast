package io.github.amichne.kast.query.protocol

import io.github.amichne.kast.kernel.OperationOutcome
import io.github.amichne.kast.protocol.contract.CallbackEffectPackDigest
import io.github.amichne.kast.protocol.contract.CallbackEffectPackIdDocument
import io.github.amichne.kast.protocol.contract.CallbackEffectPackVersionDocument
import io.github.amichne.kast.protocol.contract.QueryAppliedCallbackEffectPackDocument
import io.github.amichne.kast.protocol.contract.QueryBindingNameDocument
import io.github.amichne.kast.protocol.contract.QueryCompletionDocument
import io.github.amichne.kast.protocol.contract.QueryFromDocument
import io.github.amichne.kast.protocol.contract.QueryJoinModeDocument
import io.github.amichne.kast.protocol.contract.QueryOutputDocument
import io.github.amichne.kast.protocol.contract.QueryResultReference
import io.github.amichne.kast.protocol.contract.QueryResultRetention
import io.github.amichne.kast.protocol.contract.QueryRetentionModeDocument
import io.github.amichne.kast.protocol.contract.QueryRunRequest
import io.github.amichne.kast.protocol.contract.QueryStepDocument
import io.github.amichne.kast.query.contract.QueryBindingName
import io.github.amichne.kast.query.contract.QueryBindingRow
import io.github.amichne.kast.query.contract.QueryCount
import io.github.amichne.kast.query.contract.QueryCoverage
import io.github.amichne.kast.query.contract.QueryExecutionResult
import io.github.amichne.kast.query.contract.QueryJoinMode
import io.github.amichne.kast.query.contract.QueryResult
import io.github.amichne.kast.query.contract.QueryRetainedResult
import io.github.amichne.kast.query.contract.QueryRows
import kotlinx.coroutines.test.runTest
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertInstanceOf
import org.junit.jupiter.api.Test

/** A pack basis is fixed at admission; these cases prove it survives retention and every retained-input consumer. */
internal class RetainedCompletionBasisTest : AutomaticSymbolQueryCase() {
    private val declared =
        QueryCompletionDocument.declaredEffects(
            listOf(
                QueryAppliedCallbackEffectPackDocument(
                    CallbackEffectPackIdDocument.parse("acme-flow").refined(),
                    CallbackEffectPackVersionDocument.parse(2).refined(),
                    CallbackEffectPackDigest.parse("1".repeat(64)).refined(),
                    bounded(emptyList()),
                )
            )
        )

    @Test
    fun `a pack-qualified run publishes its basis and a read of its retained result keeps it`() = runTest {
        val protocol = CanonicalQueryProtocol(Script(listOf(listOf(row))).operations, fixture.references)
        val complete =
            execute(protocol, request.copy(completionBasis = declared, retention = QueryRetentionModeDocument.RETAIN))
        assertEquals(declared, complete.evidence.payload.question.completion)
        val read =
            protocol.executePage(
                QueryRunRequest.ReadResult.symbols(
                    (complete.evidence.payload.retention as QueryResultRetention.Retained).reference,
                    output = output,
                ),
                fixture.authority,
                budget,
            )
        assertInstanceOf(OperationOutcome.Complete::class.java, read)
        assertEquals(declared, (read as OperationOutcome.Complete).evidence.payload.question.completion)
    }

    @Test
    fun `a run without packs that reads a pack-qualified result inherits its basis through each consumer`() = runTest {
        val state = QueryStateStore()
        val source = QueryFromDocument.Result(issue(state, request.copy(completionBasis = declared)))
        val consumers =
            mapOf(
                "from" to request.copy(from = source),
                "union" to request.copy(steps = bounded(listOf(QueryStepDocument.Union(source)))),
                "intersect" to request.copy(steps = bounded(listOf(QueryStepDocument.Intersect(source)))),
                "difference" to request.copy(steps = bounded(listOf(QueryStepDocument.Difference(source)))),
            )
        for ((name, consumer) in consumers) {
            val protocol = CanonicalQueryProtocol(Script(listOf(listOf(row))).operations, fixture.references, state)
            assertEquals(declared, execute(protocol, consumer).evidence.payload.question.completion, name)
        }
    }

    @Test
    fun `a join inherits the basis of its retained right side`() = runTest {
        val state = QueryStateStore()
        val source = QueryFromDocument.Result(issue(state, request.copy(completionBasis = declared)))
        val mode =
            QueryJoinMode.Inner.create(
                    QueryBindingName.parse("origin").refined(),
                    QueryBindingName.parse("target").refined(),
                )
                .refined()
        val script =
            Script(listOf(listOf(row))) { rows, _ ->
                QueryResult(
                    QueryRows.Bindings.of(rows.map { QueryBindingRow.join(mode, row, row).refined() }, mode),
                    emptyList(),
                )
            }
        val join =
            request.copy(
                output = QueryOutputDocument.BindingRows,
                steps =
                    bounded(
                        listOf(
                            QueryStepDocument.Join(
                                QueryJoinModeDocument.Inner(
                                    QueryBindingNameDocument.parse("origin").refined(),
                                    QueryBindingNameDocument.parse("target").refined(),
                                ),
                                source,
                            )
                        )
                    ),
            )
        val protocol = CanonicalQueryProtocol(script.operations, fixture.references, state)
        assertEquals(declared, execute(protocol, join).evidence.payload.question.completion)
    }

    @Test
    fun `a run without packs over a static result stays static`() = runTest {
        val state = QueryStateStore()
        val source = QueryFromDocument.Result(issue(state, request))
        val protocol = CanonicalQueryProtocol(Script(listOf(listOf(row))).operations, fixture.references, state)
        assertEquals(
            QueryCompletionDocument(),
            execute(protocol, request.copy(from = source)).evidence.payload.question.completion,
        )
    }

    private suspend fun execute(protocol: CanonicalQueryProtocol, run: QueryRunRequest.Run) =
        protocol.execute(run, fixture.authority, budget, policy(1, retainedBytes = 128_000_000)).also {
            assertInstanceOf(OperationOutcome.Complete::class.java, it, it.toString())
        } as OperationOutcome.Complete

    private fun issue(state: QueryStateStore, run: QueryRunRequest.Run): QueryResultReference {
        val complete =
            QueryExecutionResult.Complete.create(
                QueryResult(QueryRows.Symbols.of(listOf(row)), emptyList()),
                QueryCoverage.Complete(QueryCount.parse(1).refined()),
            )
        return (state.issueResult(run, QueryRetainedResult.capture(fixture.authority, complete).refined())
                as QueryResultIssuance.Issued)
            .reference
    }
}
