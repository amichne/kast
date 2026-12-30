package io.github.amichne.kast.coordinator.query

import io.github.amichne.kast.kernel.Refinement
import io.github.amichne.kast.protocol.contract.BoundedProtocolList
import io.github.amichne.kast.protocol.contract.ProtocolText
import io.github.amichne.kast.protocol.contract.QueryAbsentFactDocument
import io.github.amichne.kast.protocol.contract.QueryExpansionScopeDocument
import io.github.amichne.kast.protocol.contract.QueryModalityDocument
import io.github.amichne.kast.protocol.contract.QueryModifierDocument
import io.github.amichne.kast.protocol.contract.QueryOutputDocument
import io.github.amichne.kast.protocol.contract.QueryPredicateDocument
import io.github.amichne.kast.protocol.contract.QueryRunRequest
import io.github.amichne.kast.protocol.contract.QueryStepDocument
import io.github.amichne.kast.protocol.contract.QuerySymbolFieldDocument
import io.github.amichne.kast.protocol.contract.QueryTypePositionDocument
import io.github.amichne.kast.protocol.registry.PublicToolIdentity
import kotlinx.serialization.json.Json
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertInstanceOf
import org.junit.jupiter.api.Test

class PublicToolPredicateTest {
    @Test
    fun `each predicate and the facts field lower to their canonical documents`() {
        val expected =
            listOf(
                QueryPredicateDocument.Annotation(text("sample.Marker")),
                QueryPredicateDocument.Modifier(list(QueryModifierDocument.SUSPEND, QueryModifierDocument.OPEN)),
                QueryPredicateDocument.Modality(list(QueryModalityDocument.OPEN)),
                QueryPredicateDocument.DeclaredType(QueryTypePositionDocument.RETURN, text("kotlin.Int")),
                QueryPredicateDocument.Parameters(text("(kotlin.String, vararg kotlin.Int?)")),
            ) +
                QueryAbsentFactDocument.entries.map(QueryPredicateDocument::None) +
                QueryPredicateDocument.NotCalledIn(QueryExpansionScopeDocument.Workspace)

        val request = assertInstanceOf(QueryRunRequest.Run::class.java, admittedRequest())
        assertEquals(expected.map(QueryStepDocument::Where), request.steps.values)
        assertEquals(QueryOutputDocument.Symbols(list(QuerySymbolFieldDocument.FACTS)), request.output)
    }

    private fun admittedRequest(): QueryRunRequest {
        val arguments =
            Json.parseToJsonElement(
                checkNotNull(javaClass.getResource("/public-tools/fact-predicates.json")).readText()
            )
        val admitted = PublicToolContract.admit(PublicToolIdentity.QUERY_SYMBOLS, arguments).refined()
        return assertInstanceOf(PublicToolCanonical.Query::class.java, admitted.canonical).request
    }

    private fun text(value: String) = ProtocolText.parse(value).refined()

    private fun <Value> list(vararg values: Value) = BoundedProtocolList.create(values.toList()).refined()

    private fun <Value, Failure> Refinement<Value, Failure>.refined(): Value =
        when (this) {
            is Refinement.Refined -> value
            is Refinement.Rejected -> error("Expected a refined value, got $failure")
        }
}
