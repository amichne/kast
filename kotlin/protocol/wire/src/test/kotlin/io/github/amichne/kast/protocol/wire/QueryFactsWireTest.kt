package io.github.amichne.kast.protocol.wire

import io.github.amichne.kast.kernel.Refinement
import io.github.amichne.kast.protocol.contract.BoundedProtocolList
import io.github.amichne.kast.protocol.contract.ProtocolText
import io.github.amichne.kast.protocol.contract.QueryAnnotationResolutionDocument
import io.github.amichne.kast.protocol.contract.QueryAnnotationsDocument
import io.github.amichne.kast.protocol.contract.QueryDeclarationFactsDocument
import io.github.amichne.kast.protocol.contract.QueryDeclarationTypesDocument
import io.github.amichne.kast.protocol.contract.QueryModalityFactDocument
import io.github.amichne.kast.protocol.contract.QueryModifierDocument
import io.github.amichne.kast.protocol.contract.QueryReferenceDocument
import io.github.amichne.kast.protocol.contract.QueryResultItemDocument
import io.github.amichne.kast.protocol.contract.SymbolIdDocument
import io.github.amichne.kast.protocol.contract.SymbolKindDocument
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.encodeToJsonElement
import kotlinx.serialization.json.jsonObject
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Test

class QueryFactsWireTest {
    private val json = Json {
        encodeDefaults = true
        explicitNulls = true
    }

    @Test
    fun `the facts of a row survive the wire and an unselected field stays absent`() {
        val item = symbol(facts())

        val wire = item.toWire()

        val encoded = json.encodeToJsonElement(QueryResultItemWireDocument.serializer(), wire).jsonObject
        assertEquals(
            Json.parseToJsonElement(
                checkNotNull(javaClass.getResource("/query/symbol-facts.expected.json")).readText()
            ),
            encoded.getValue("facts"),
        )
        assertEquals(item, (wire.toContract() as WireDocumentConversion.Converted).value)
        val unselected = json.encodeToJsonElement(QueryResultItemWireDocument.serializer(), symbol(null).toWire())
        assertFalse("facts" in unselected.jsonObject)
    }

    private fun facts() =
        QueryDeclarationFactsDocument(
            annotations =
                QueryAnnotationsDocument(QueryAnnotationResolutionDocument.COMPLETE, list(text("sample.Marker"))),
            modifiers = list(QueryModifierDocument.SUSPEND),
            modality = QueryModalityFactDocument.OPEN,
            types =
                QueryDeclarationTypesDocument(
                    context = text("(sample.Scope)"),
                    parameters = text("(kotlin.String)"),
                    result = text("kotlin.Int"),
                ),
        )

    private fun symbol(facts: QueryDeclarationFactsDocument?) =
        QueryResultItemDocument.ExactSymbol(
            ref = QueryReferenceDocument.ExactSymbol(text("exact:v2:opaque")),
            kind = SymbolKindDocument.FUNCTION,
            name = null,
            location = null,
            signature = null,
            connections = list(),
            symbolId = SymbolIdDocument.parse("sym:" + "A".repeat(43)).refined(),
            facts = facts,
        )

    private fun text(value: String) = ProtocolText.parse(value).refined()

    private fun <Value> list(vararg values: Value) = BoundedProtocolList.create(values.toList()).refined()

    private fun <Value, Failure> Refinement<Value, Failure>.refined(): Value =
        when (this) {
            is Refinement.Refined -> value
            is Refinement.Rejected -> error("Expected a refined value, got $failure")
        }
}
