package io.github.amichne.kast.protocol.contract

import io.github.amichne.kast.kernel.Refinement
import kotlinx.serialization.SerializationException
import kotlinx.serialization.json.Json
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNotEquals
import org.junit.jupiter.api.Assertions.assertThrows
import org.junit.jupiter.api.Test

internal class QuerySubqueryDocumentTest {
    private val source =
        QueryFromDocument.Symbols(
            QueryMatchDocument.All,
            QueryScopeDocument(sourceSets = null, directory = null, packageName = null),
            bounded(QueryDeclarationKindDocument.FUNCTION),
        )
    private val handle =
        QueryFromDocument.Result(QueryResultReference.parse("result:v1:00000000-0000-0000-0000-000000000001").refined())
    private val callees = QueryStepDocument.Related(RelationKindDocument.CALLEES)
    private val inner = QueryStepDocument.Join(QueryJoinModeDocument.Inner(name("left"), name("right")), handle)

    @Test
    fun `a sub-query answers with declarations`() {
        val accepted =
            listOf(
                emptyList(),
                listOf(callees, QueryStepDocument.Distinct),
                listOf(inner, QueryStepDocument.ProjectBinding(name("right")), callees),
                listOf(QueryStepDocument.Join(QueryJoinModeDocument.Anti, handle)),
            )
        for (steps in accepted) assertEquals(steps, create(source, steps).refined().steps.values)
        // Kast restores a retained result before it knows the kind of its rows.
        val projected = listOf(QueryStepDocument.ProjectBinding(name("left")))
        assertEquals(projected, create(handle, projected).refined().steps.values)
    }

    @Test
    fun `a shape that gives no declarations is rejected`() {
        val rejected =
            mapOf(
                listOf(callees, QueryStepDocument.Trace()) to QuerySubqueryFailure.TRACE_STEP,
                listOf(inner) to QuerySubqueryFailure.BINDING_ROWS,
                listOf(inner, callees) to QuerySubqueryFailure.BINDING_ROWS,
                listOf(QueryStepDocument.ProjectBinding(name("left"))) to QuerySubqueryFailure.PROJECTION_WITHOUT_JOIN,
                listOf(inner, QueryStepDocument.ProjectBinding(name("other"))) to
                    QuerySubqueryFailure.UNKNOWN_BINDING_NAME,
            )
        for ((steps, failure) in rejected) assertEquals(Refinement.Rejected(failure), create(source, steps), "$steps")
    }

    @Test
    fun `a sub-query nests to a fixed depth`() {
        var deepest = create(source, emptyList()).refined()
        repeat(MAX_SUBQUERY_DEPTH - 1) { deepest = create(source, listOf(minus(deepest))).refined() }
        assertEquals(
            Refinement.Rejected(QuerySubqueryFailure.NESTED_TOO_DEEPLY),
            create(source, listOf(minus(deepest))),
        )
    }

    @Test
    fun `a run keeps its sub-query on the wire, and decoding proves the shape again`() {
        val run = run(listOf(minus(create(source, listOf(callees)).refined())))
        val encoded = Json.encodeToString(QueryRunRequest.serializer(), run)
        assertEquals(run, Json.decodeFromString(QueryRunRequest.serializer(), encoded))

        val traced = encoded.replace(""""type":"RELATED","relation":"CALLEES"""", """"type":"TRACE"""")
        assertNotEquals(encoded, traced)
        assertThrows(SerializationException::class.java) {
            Json.decodeFromString(QueryRunRequest.serializer(), traced)
        }
    }

    @Test
    fun `a scope inside a sub-query has the same syntax as a scope of the run`() {
        val directory = QueryDirectoryScopeDocument(text("../outside"), QueryContainmentDocument.DIRECT)
        val outside = create(source.copy(scope = source.scope.copy(directory = directory)), emptyList()).refined()
        assertThrows(SerializationException::class.java) {
            Json.encodeToString(QueryRunRequest.serializer(), run(listOf(minus(outside))))
        }
    }

    private fun create(from: QuerySubquerySourceDocument, steps: List<QueryStepDocument>) =
        QuerySubqueryDocument.create(from, BoundedProtocolList.create(steps).refined())

    private fun minus(subquery: QuerySubqueryDocument) =
        QueryStepDocument.Difference(QuerySetOperandDocument.Query(subquery))

    private fun run(steps: List<QueryStepDocument>) =
        QueryRunRequest.Run(
            from = source,
            steps = BoundedProtocolList.create(steps).refined(),
            output = QueryOutputDocument.Symbols(bounded(QuerySymbolFieldDocument.NAME)),
            execution =
                QueryExecutionDocument(
                    QueryExecutionKindDocument.EXHAUSTIVE,
                    QueryExecutionBudgetDocument.INTERACTIVE,
                ),
        )

    private fun name(value: String) = QueryBindingNameDocument.parse(value).refined()

    private fun text(value: String) = ProtocolText.parse(value).refined()

    private fun <Value> bounded(vararg values: Value) = BoundedProtocolList.create(values.toList()).refined()

    private fun <Value, Failure> Refinement<Value, Failure>.refined(): Value =
        when (this) {
            is Refinement.Refined -> value
            is Refinement.Rejected -> error("Rejected: $failure")
        }
}
