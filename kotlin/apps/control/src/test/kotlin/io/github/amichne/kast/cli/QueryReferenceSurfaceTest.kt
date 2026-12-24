package io.github.amichne.kast.cli

import com.networknt.schema.InputFormat
import com.networknt.schema.SchemaRegistry
import com.networknt.schema.SpecificationVersion
import io.github.amichne.kast.coordinator.query.PublicToolCanonical
import io.github.amichne.kast.coordinator.query.PublicToolContract
import io.github.amichne.kast.evidence.read.fixtures.readTestGeneration
import io.github.amichne.kast.kernel.EvidenceBasis
import io.github.amichne.kast.kernel.EvidenceEnvelope
import io.github.amichne.kast.kernel.OperationOutcome
import io.github.amichne.kast.kernel.Refinement
import io.github.amichne.kast.protocol.contract.BoundedProtocolList
import io.github.amichne.kast.protocol.contract.CanonicalOperation
import io.github.amichne.kast.protocol.contract.ProtocolOffset
import io.github.amichne.kast.protocol.contract.ProtocolText
import io.github.amichne.kast.protocol.contract.QueryBindingCellDocument
import io.github.amichne.kast.protocol.contract.QueryBindingNameDocument
import io.github.amichne.kast.protocol.contract.QueryExactFailureDocument
import io.github.amichne.kast.protocol.contract.QueryFromDocument
import io.github.amichne.kast.protocol.contract.QueryItemFailureDocument
import io.github.amichne.kast.protocol.contract.QueryPredicateFailureDocument
import io.github.amichne.kast.protocol.contract.QueryReferenceDocument
import io.github.amichne.kast.protocol.contract.QueryRefinementLocationDocument
import io.github.amichne.kast.protocol.contract.QueryRelationFailureDocument
import io.github.amichne.kast.protocol.contract.QueryResultItemDocument
import io.github.amichne.kast.protocol.contract.QueryResultRowReference
import io.github.amichne.kast.protocol.contract.QueryRunRequest
import io.github.amichne.kast.protocol.contract.QueryRunResult
import io.github.amichne.kast.protocol.contract.RelationKindDocument
import io.github.amichne.kast.protocol.contract.SourceReadAnchorDocument
import io.github.amichne.kast.protocol.contract.SymbolIdDocument
import io.github.amichne.kast.protocol.contract.SymbolKindDocument
import io.github.amichne.kast.protocol.registry.PublicToolIdentity
import io.github.amichne.kast.protocol.wire.presentation.CanonicalQueryCliDocuments
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

/** Representation and admission tests; the synthetic references do not establish live IDE authority. */
class QueryReferenceSurfaceTest {
    private val json = Json { encodeDefaults = true }
    private val schema = LiveReadOutputSchemaTest()
    private val exactToken = "exact:v5:" + "A".repeat(22)

    @Test
    fun `query items expose the issued reference once without canonical identity reconstruction`() {
        val item = exact()
        val document = project(listOf(item))
        schema.assertAdmits(CanonicalOperation.QUERY_RUN, document)
        val output = document.getValue("items").jsonArray.single().jsonObject
        assertEquals(JsonPrimitive(exactToken), output["ref"])
        assertEquals(JsonPrimitive("EXACT_SYMBOL"), output["type"])
        assertEquals(
            setOf("type", "ref", "kind", "name", "location", "signature", "connections"),
            output.keys,
        )
        assertEquals(JsonPrimitive("run"), output["name"])
        // These fields remain governed by the existing requested projection in this iteration.
        assertEquals(JsonNull, output["location"])
        assertEquals(JsonNull, output["signature"])
        assertTrue(output.getValue("connections").jsonArray.isEmpty())
    }

    @Test
    fun `retained query item carries its separate row identity through the advertised output schema`() {
        val rowId = QueryResultRowReference.parse("result-row:v1:00000000-0000-0000-0000-000000000001").refined()
        val document = project(listOf(exact().copy(rowId = rowId)))
        schema.assertAdmits(CanonicalOperation.QUERY_RUN, document)
        val output = document.getValue("items").jsonArray.single().jsonObject
        assertEquals(JsonPrimitive(rowId.value), output["row_id"])
        assertEquals(JsonPrimitive(exactToken), output["ref"])
    }

    @Test
    fun `every result kind admits issued row IDs and rejects truncated UUIDs`() {
        val issued = QueryResultRowReference.parse("result-row:v1:e85ea4e5-2988-4b9d-ac44-ba1616424741").refined()
        val encoded = json.encodeToString(QueryResultRowReference.serializer(), issued)
        val malformed = json.encodeToString("result-row:v1:e85ea4e5-2988-4b9d-ba1616424741")
        val registry = SchemaRegistry.withDefaultDialect(SpecificationVersion.DRAFT_2020_12)
        val definitions = installedSemanticResultSchema(CanonicalOperation.QUERY_RUN).getValue("\$defs").jsonObject
        val variants = definitions.getValue("queryResultItem").jsonObject.getValue("anyOf").jsonArray
        assertEquals(10, variants.size)
        for (variant in variants) {
            val properties = variant.jsonObject.getValue("properties").jsonObject
            val discriminator = properties.getValue("type").jsonObject
            val kind =
                (discriminator["const"] ?: discriminator.getValue("enum").jsonArray.single()).jsonPrimitive.content
            if (kind == "IMPACT_WITNESS") {
                assertEquals(false, "row_id" in properties)
                continue
            }
            val rowSchema = registry.getSchema(properties.getValue("row_id").toString())
            assertTrue(rowSchema.validate(encoded, InputFormat.JSON).isEmpty(), kind)
            assertTrue(rowSchema.validate(malformed, InputFormat.JSON).isNotEmpty(), kind)
        }
    }

    @Test
    fun `joined binding row retains both named exact cells in the installed output schema`() {
        val rowId = QueryResultRowReference.parse("result-row:v1:e85ea4e5-2988-4b9d-ac44-ba1616424741").refined()
        val row =
            QueryResultItemDocument.BindingRow.create(
                    QueryBindingCellDocument.Symbol(QueryBindingNameDocument.parse("left").refined(), exact()),
                    QueryBindingCellDocument.Symbol(QueryBindingNameDocument.parse("right").refined(), exact()),
                )
                .refined()
                .withRowId(rowId)
        val document = project(listOf(row))
        schema.assertAdmits(CanonicalOperation.QUERY_RUN, document)
        val item = document.getValue("items").jsonArray.single().jsonObject
        assertEquals(JsonPrimitive("BINDING_ROW"), item["type"])
        assertEquals(JsonPrimitive(rowId.value), item["row_id"])
        assertEquals(JsonPrimitive("left"), item.getValue("left").jsonObject["name"])
        assertEquals(JsonPrimitive("right"), item.getValue("right").jsonObject["name"])
        assertEquals(JsonPrimitive(exactToken), item.getValue("left").jsonObject.getValue("symbol").jsonObject["ref"])
        assertEquals(JsonPrimitive(exactToken), item.getValue("right").jsonObject.getValue("symbol").jsonObject["ref"])
    }

    @Test
    fun `legacy reference objects and duplicated identity aliases are not the new output contract`() {
        val legacy = json.encodeToJsonElement(LegacyReference.serializer(), LegacyReference("EXACT_SYMBOL", exactToken))
        for (invalid in
            listOf(
                InvalidExactItem(legacy),
                InvalidExactItem(JsonPrimitive(exactToken), symbolRef = exactToken),
                InvalidExactItem(JsonPrimitive(exactToken), symbolId = "sym:" + "A".repeat(43)),
            )) {
            schema.assertRejects(CanonicalOperation.QUERY_RUN, negative(invalid))
        }
    }

    @Test
    fun `the returned exact reference is copied verbatim into query and source admission`() {
        val returned =
            project(listOf(exact()))
                .getValue("items")
                .jsonArray
                .single()
                .jsonObject
                .getValue("ref")
                .jsonPrimitive
                .content
        val followup = json.parseToJsonElement(PublicQueryInputFixture.references(listOf(returned)))
        val admitted = PublicToolContract.admit(PublicToolIdentity.QUERY_SYMBOLS, followup).refined()
        val request = (admitted.canonical as PublicToolCanonical.Query).request as QueryRunRequest.Run
        val references = request.from as QueryFromDocument.References
        assertEquals(returned, references.values.values.single().token.value)
        assertTrue(request.steps.values.isEmpty())

        val source = SourceReadAnchorDocument.admit(text(returned)).refined()
        assertTrue(source is SourceReadAnchorDocument.Symbol)
        assertEquals(text(returned), (source as SourceReadAnchorDocument.Symbol).selector)
    }

    @Test
    fun `reference projection does not insert deduplication or reorder results`() {
        val second = "exact:v5:" + "B".repeat(22)
        val document = project(listOf(exact(), exact(second), exact()))
        schema.assertAdmits(CanonicalOperation.QUERY_RUN, document)
        assertEquals(
            listOf(exactToken, second, exactToken),
            document.getValue("items").jsonArray.map { it.jsonObject.getValue("ref").jsonPrimitive.content },
        )
    }

    @Test
    fun `query item failures preserve the reference and the finite failure`() {
        val exact = QueryReferenceDocument.ExactSymbol(text(exactToken))
        val failures =
            listOf(
                QueryItemFailureDocument.Refinement(
                    QueryRefinementLocationDocument(text("/workspace/Subject.kt"), ProtocolOffset.parse(42).refined()),
                    QueryExactFailureDocument.STALE_GENERATION,
                ),
                QueryItemFailureDocument.ExactReference(exact, QueryExactFailureDocument.STALE_GENERATION),
                QueryItemFailureDocument.Predicate(exact, QueryPredicateFailureDocument.PREDICATE_UNPROVEN),
                QueryItemFailureDocument.Relation(
                    exact,
                    RelationKindDocument.CALLERS,
                    QueryRelationFailureDocument.STALE_SELECTOR,
                ),
            )
        val document = project(emptyList(), failures)
        schema.assertAdmits(CanonicalOperation.QUERY_RUN, document)
        val output = document.getValue("failures").jsonArray.map { it.jsonObject }
        assertEquals(
            listOf(exactToken, exactToken, exactToken),
            output.drop(1).map { it.getValue("ref").jsonPrimitive.content },
        )
        assertEquals(null, output.first()["ref"])
        assertEquals(JsonPrimitive(42), output.first().getValue("location").jsonObject.getValue("offset"))
        assertEquals(
            listOf("REFINEMENT", "EXACT_REFERENCE", "PREDICATE", "RELATION"),
            output.map { it.getValue("type").jsonPrimitive.content },
        )
        assertEquals(
            listOf("STALE_GENERATION", "STALE_GENERATION", "PREDICATE_UNPROVEN", "STALE_SELECTOR"),
            output.map { it.getValue("reason").jsonPrimitive.content },
        )
        assertEquals(JsonPrimitive("CALLERS"), output.last()["relation"])
    }

    @Test
    fun `reference families have named reusable standalone output schemas`() {
        val definitions = installedSemanticResultSchema(CanonicalOperation.QUERY_RUN).getValue("\$defs").jsonObject
        for (name in listOf("ExactSymbolRef", "ContinuationRef")) {
            assertEquals(JsonPrimitive("string"), definitions.getValue(name).jsonObject["type"], name)
        }
        assertEquals(JsonPrimitive("^exact:v[2345]:"), definitions.getValue("ExactSymbolRef").jsonObject["pattern"])
    }

    private fun exact(token: String = exactToken) =
        QueryResultItemDocument.ExactSymbol(
            QueryReferenceDocument.ExactSymbol(text(token)),
            SymbolKindDocument.FUNCTION,
            text("run"),
            null,
            null,
            bounded(emptyList()),
            SymbolIdDocument.parse("sym:" + "A".repeat(43)).refined(),
        )

    private fun project(
        items: List<QueryResultItemDocument>,
        failures: List<QueryItemFailureDocument> = emptyList(),
    ): JsonObject {
        val outcome =
            CanonicalQueryCliDocuments.project(
                OperationOutcome.Complete(
                    EvidenceEnvelope(
                        CanonicalOperation.QUERY_RUN.id,
                        EvidenceBasis.Published(readTestGeneration(7).refined()),
                        QueryRunResult(fixtureQueryQuestion(), bounded(items), bounded(failures)),
                    )
                )
            )
        return with(schema) { outcome.document() }
    }

    private fun text(value: String) = ProtocolText.parse(value).refined()

    private fun <T> bounded(values: List<T>) = BoundedProtocolList.create(values).refined()

    private fun <T, F> Refinement<T, F>.refined(): T = (this as Refinement.Refined).value

    private fun negative(item: InvalidExactItem): JsonObject =
        json.encodeToJsonElement(InvalidQueryOutput.serializer(), InvalidQueryOutput(listOf(item))).jsonObject

    @Serializable
    private data class InvalidQueryOutput(
        val items: List<InvalidExactItem>,
        val operation: String = "query.run",
        val status: String = "complete",
        val failures: List<String> = emptyList(),
    )

    // JsonElement is confined to a deliberately incompatible reference in negative schema fixtures.
    @OptIn(kotlinx.serialization.ExperimentalSerializationApi::class)
    @Serializable
    private data class InvalidExactItem(
        val ref: JsonElement,
        val type: String = "EXACT_SYMBOL",
        val kind: String = "function",
        val name: String = "run",
        val location: String? = null,
        val signature: String? = null,
        val connections: List<String> = emptyList(),
        @kotlinx.serialization.EncodeDefault(kotlinx.serialization.EncodeDefault.Mode.NEVER)
        @SerialName("symbol_ref")
        val symbolRef: String? = null,
        @kotlinx.serialization.EncodeDefault(kotlinx.serialization.EncodeDefault.Mode.NEVER)
        @SerialName("symbol_id")
        val symbolId: String? = null,
    )

    @Serializable private data class LegacyReference(val kind: String, val token: String)
}

private fun fixtureQueryQuestion(): io.github.amichne.kast.protocol.contract.QueryQuestionDocument {
    fun <Value, Failure> fixtureValue(value: io.github.amichne.kast.kernel.Refinement<Value, Failure>): Value =
        when (value) {
            is io.github.amichne.kast.kernel.Refinement.Refined -> value.value
            is io.github.amichne.kast.kernel.Refinement.Rejected -> error("Invalid question fixture: ${value.failure}")
        }
    return io.github.amichne.kast.protocol.contract.QueryQuestionDocument(
        io.github.amichne.kast.protocol.contract.QueryFromDocument.Location(
            fixtureValue(io.github.amichne.kast.protocol.contract.ProtocolText.parse("Fixture.kt")),
            fixtureValue(io.github.amichne.kast.protocol.contract.ProtocolOffset.parse(0)),
        ),
        fixtureValue(io.github.amichne.kast.protocol.contract.BoundedProtocolList.create(emptyList())),
        io.github.amichne.kast.protocol.contract.QueryOutputDocument.Symbols(
            fixtureValue(
                io.github.amichne.kast.protocol.contract.BoundedProtocolList.create(
                    listOf(io.github.amichne.kast.protocol.contract.QuerySymbolFieldDocument.NAME)
                )
            )
        ),
    )
}
