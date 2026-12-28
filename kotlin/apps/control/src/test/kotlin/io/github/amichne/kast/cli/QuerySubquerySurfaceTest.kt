package io.github.amichne.kast.cli

import com.networknt.schema.InputFormat
import com.networknt.schema.SchemaRegistry
import com.networknt.schema.SpecificationVersion
import io.github.amichne.kast.cli.rpc.QueryCostAdvice
import io.github.amichne.kast.cli.rpc.QueryCostPlanReply
import io.github.amichne.kast.cli.rpc.costAdvice
import io.github.amichne.kast.kernel.Refinement
import io.github.amichne.kast.protocol.contract.BoundedProtocolList
import io.github.amichne.kast.protocol.contract.ProtocolText
import io.github.amichne.kast.protocol.contract.QueryContainmentDocument
import io.github.amichne.kast.protocol.contract.QueryDeclarationKindDocument
import io.github.amichne.kast.protocol.contract.QueryDirectoryScopeDocument
import io.github.amichne.kast.protocol.contract.QueryExecutionBudgetDocument
import io.github.amichne.kast.protocol.contract.QueryExecutionDocument
import io.github.amichne.kast.protocol.contract.QueryExecutionKindDocument
import io.github.amichne.kast.protocol.contract.QueryFromDocument
import io.github.amichne.kast.protocol.contract.QueryJoinModeDocument
import io.github.amichne.kast.protocol.contract.QueryMatchDocument
import io.github.amichne.kast.protocol.contract.QueryOutputDocument
import io.github.amichne.kast.protocol.contract.QueryRunRequest
import io.github.amichne.kast.protocol.contract.QueryScopeDocument
import io.github.amichne.kast.protocol.contract.QuerySetOperandDocument
import io.github.amichne.kast.protocol.contract.QueryStepDocument
import io.github.amichne.kast.protocol.contract.QuerySubqueryDocument
import io.github.amichne.kast.protocol.contract.QuerySymbolFieldDocument
import kotlinx.serialization.json.Json
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class QuerySubquerySurfaceTest {
    @Test
    fun `the published plan schema admits nested sub-queries and closes each level`() {
        val request = run(anti(subquery("src/test", anti(subquery("src/shared")))))
        val plan =
            Json.encodeToString(QueryCostPlanReply.serializer(), QueryCostPlanReply.Planned(request, emptyList()))
        val schema =
            SchemaRegistry.withDefaultDialect(SpecificationVersion.DRAFT_2020_12)
                .getSchema(queryPlanOutputSchema().toString())
        val failures = schema.validate(plan, InputFormat.JSON)
        assertTrue(failures.isEmpty(), failures.joinToString("\n"))

        val inner = plan.lastIndexOf("\"src/shared\"")
        val open = plan.replaceRange(inner, inner + "\"src/shared\"".length, "\"src/shared\",\"unknown\":true")
        assertFalse(schema.validate(open, InputFormat.JSON).isEmpty())
    }

    @Test
    fun `a plan advises on the cost of a sub-query`() {
        val outer = setOf(QueryCostAdvice.USE_EXACT_NAME_OR_REFERENCE)
        assertEquals(outer, run().costAdvice().toSet())
        assertEquals(outer, run(anti(subquery("src/test"))).costAdvice().toSet())
        assertEquals(
            outer + QueryCostAdvice.NARROW_DISCOVERY_SCOPE,
            run(anti(subquery("src/test", anti(subquery("."))))).costAdvice().toSet(),
        )
    }

    private fun run(vararg steps: QueryStepDocument) =
        QueryRunRequest.Run(
            from = source("src/main"),
            steps = bounded(steps.toList()),
            output = QueryOutputDocument.Symbols(bounded(listOf(QuerySymbolFieldDocument.NAME))),
            execution =
                QueryExecutionDocument(QueryExecutionKindDocument.EXHAUSTIVE, QueryExecutionBudgetDocument.INTERACTIVE),
        )

    private fun anti(right: QuerySubqueryDocument) =
        QueryStepDocument.Join(QueryJoinModeDocument.Anti, QuerySetOperandDocument.Query(right))

    private fun subquery(path: String, vararg steps: QueryStepDocument) =
        QuerySubqueryDocument.create(source(path), bounded(steps.toList())).refined()

    private fun source(path: String) =
        QueryFromDocument.Symbols(
            QueryMatchDocument.All,
            QueryScopeDocument(
                sourceSets = null,
                directory =
                    QueryDirectoryScopeDocument(
                        ProtocolText.parse(path).refined(),
                        QueryContainmentDocument.DESCENDANTS,
                    ),
                packageName = null,
            ),
            bounded(listOf(QueryDeclarationKindDocument.FUNCTION)),
        )

    private fun <Value> bounded(values: List<Value>) = BoundedProtocolList.create(values).refined()

    private fun <Value, Failure> Refinement<Value, Failure>.refined(): Value =
        when (this) {
            is Refinement.Refined -> value
            is Refinement.Rejected -> error("Rejected: $failure")
        }
}
