package io.github.amichne.kast.coordinator.query

import io.github.amichne.kast.kernel.Refinement
import io.github.amichne.kast.protocol.contract.BoundedProtocolList
import io.github.amichne.kast.protocol.contract.ProtocolText
import io.github.amichne.kast.protocol.contract.QueryBindingNameDocument
import io.github.amichne.kast.protocol.contract.QueryDeclarationKindDocument
import io.github.amichne.kast.protocol.contract.QueryFromDocument
import io.github.amichne.kast.protocol.contract.QueryJoinModeDocument
import io.github.amichne.kast.protocol.contract.QueryRunRequest
import io.github.amichne.kast.protocol.contract.QuerySetOperandDocument
import io.github.amichne.kast.protocol.contract.QueryStepDocument
import io.github.amichne.kast.protocol.contract.QuerySubqueryDocument
import io.github.amichne.kast.protocol.registry.PublicToolIdentity
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.encodeToJsonElement
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNotEquals
import org.junit.jupiter.api.Test

class PublicToolSubqueryTest {
    @Test
    fun `each set and join step takes a sub-query as its right input`() {
        val operand = subquery(listOf(PublicToolExpandRelation(PublicToolRelation.CALLEES)))
        val request =
            run(
                listOf(
                    PublicToolIntersect(operand),
                    PublicToolUnion(operand),
                    PublicToolDifference(operand),
                    PublicToolJoin(PublicToolSemiJoinMode, operand),
                    PublicToolJoin(PublicToolAntiJoinMode, operand),
                )
            )

        val lowered = request.steps.values
        assertEquals(5, lowered.size)
        val right = lowered.map { step ->
            when (step) {
                is QueryStepDocument.Intersect -> step.right
                is QueryStepDocument.Union -> step.right
                is QueryStepDocument.Difference -> step.right
                is QueryStepDocument.Join -> step.right
                is QueryStepDocument.Concat,
                QueryStepDocument.Distinct,
                is QueryStepDocument.ProjectBinding,
                is QueryStepDocument.Related,
                is QueryStepDocument.Trace,
                is QueryStepDocument.Walk,
                is QueryStepDocument.Where -> error("Unexpected step $step")
            }
        }
        val query = right.map(::subqueryOf).distinct().single()
        val source = query.from
        check(source is QueryFromDocument.Symbols) { "Unexpected source $source" }
        assertEquals(listOf(QueryDeclarationKindDocument.FUNCTION), source.declarationKinds.values)
        assertEquals("services/orders", source.scope.directory?.path?.value)
        assertEquals(1, query.steps.values.size)
        assertEquals(
            listOf(QueryJoinModeDocument.Semi, QueryJoinModeDocument.Anti),
            lowered.filterIsInstance<QueryStepDocument.Join>().map(QueryStepDocument.Join::mode),
        )
    }

    @Test
    fun `a sub-query that gives no declarations names its rule`() {
        val operand = subquery(emptyList())
        val inner = PublicToolJoin(PublicToolInnerJoinMode(name("left"), name("right")), operand)
        assertEquals(PublicToolRule.SUBQUERY_DECLARATIONS, rejectedRule(subquery(listOf(inner))))
        assertEquals(
            PublicToolRule.SUBQUERY_BINDING,
            rejectedRule(subquery(listOf(PublicToolProjectBinding(name("left"))))),
        )
        assertEquals(
            PublicToolRule.SUBQUERY_BINDING,
            rejectedRule(subquery(listOf(inner, PublicToolProjectBinding(name("other"))))),
        )
        val nested = (1..8).fold(operand) { right, _ -> subquery(listOf(PublicToolIntersect(right))) }
        assertEquals(PublicToolRule.SUBQUERY_DEPTH, rejectedRule(nested))
    }

    @Test
    fun `an impact source and an unknown field are no part of a sub-query`() {
        val encoded = Json.encodeToString(document(listOf(PublicToolIntersect(subquery(emptyList())))))
        val operand = """"type":"QUERY""""
        val source = """$operand,"source":{"type":"ALL_DECLARATIONS""""
        for ((valid, invalid) in
            listOf(
                operand to """$operand,"terminal_step":{"type":"EMIT"}""",
                source to """$operand,"source":{"type":"IMPACT"""",
            )) {
            val changed = encoded.replace(valid, invalid)
            assertNotEquals(encoded, changed)
            assertEquals(
                Refinement.Rejected(PublicToolInputFailure.SchemaRejected),
                PublicToolContract.admit(PublicToolIdentity.QUERY_SYMBOLS, Json.parseToJsonElement(changed)),
            )
        }
    }

    private fun rejectedRule(operand: PublicToolSubquery): PublicToolRule =
        when (val admitted = admit(listOf(PublicToolIntersect(operand)))) {
            is Refinement.Refined -> error("Admitted $operand")
            is Refinement.Rejected ->
                when (val failure = admitted.failure) {
                    is PublicToolInputFailure.Parameter -> {
                        assertEquals(PublicToolParameter.SUBQUERY, failure.parameter)
                        failure.rule
                    }
                    is PublicToolInputFailure.SourceAnchor,
                    PublicToolInputFailure.SchemaMismatch,
                    PublicToolInputFailure.SchemaRejected,
                    PublicToolInputFailure.SyntaxRejected -> error("Unexpected failure $failure")
                }
        }

    private fun subqueryOf(operand: QuerySetOperandDocument): QuerySubqueryDocument =
        when (operand) {
            is QuerySetOperandDocument.Query -> operand.query
            is QueryFromDocument.Result -> error("Unexpected retained input $operand")
        }

    private fun run(steps: List<PublicToolStep>): QueryRunRequest.Run =
        when (val admitted = admit(steps)) {
            is Refinement.Rejected -> error("Rejected: ${admitted.failure}")
            is Refinement.Refined -> {
                val canonical = admitted.value.canonical
                check(canonical is PublicToolCanonical.Query) { "Unexpected request $canonical" }
                val request = canonical.request
                check(request is QueryRunRequest.Run) { "Unexpected request $request" }
                request
            }
        }

    private fun admit(steps: List<PublicToolStep>) =
        PublicToolContract.admit(PublicToolIdentity.QUERY_SYMBOLS, Json.encodeToJsonElement(document(steps)))

    private fun document(steps: List<PublicToolStep>) =
        PublicToolQuerySymbols(PublicToolRunAction(source(), bounded(steps), PublicToolEmit()))

    private fun subquery(steps: List<PublicToolStep>) = PublicToolSubquery(source(), bounded(steps))

    private fun source() =
        PublicToolAllSource(
            bounded(listOf(PublicToolAllDeclarationKinds.FUNCTION)),
            PublicToolDirectoryScope(ProtocolText.parse("services/orders").refined()),
        )

    private fun name(value: String) = QueryBindingNameDocument.parse(value).refined()

    private fun <Value> bounded(values: List<Value>) = BoundedProtocolList.create(values).refined()

    private fun <Value, Failure> Refinement<Value, Failure>.refined(): Value =
        when (this) {
            is Refinement.Refined -> value
            is Refinement.Rejected -> error("Rejected: $failure")
        }
}
