package io.github.amichne.kast.coordinator.query

import io.github.amichne.kast.kernel.Refinement
import io.github.amichne.kast.protocol.contract.BoundedProtocolList
import io.github.amichne.kast.protocol.contract.DeclarationKeyDocument
import io.github.amichne.kast.protocol.contract.ProtocolText
import io.github.amichne.kast.protocol.contract.QueryContainmentDocument
import io.github.amichne.kast.protocol.contract.QueryDeclarationKindDocument
import io.github.amichne.kast.protocol.contract.QueryExecutionModeDocument
import io.github.amichne.kast.protocol.contract.QueryExpansionScopeDocument
import io.github.amichne.kast.protocol.contract.QueryFromDocument
import io.github.amichne.kast.protocol.contract.QueryLocalDeclarationsDocument.EXCLUDE
import io.github.amichne.kast.protocol.contract.QueryMatchDocument
import io.github.amichne.kast.protocol.contract.QueryOutputDocument
import io.github.amichne.kast.protocol.contract.QueryPackageScopeDocument
import io.github.amichne.kast.protocol.contract.QueryReferenceDocument
import io.github.amichne.kast.protocol.contract.QueryRetentionModeDocument
import io.github.amichne.kast.protocol.contract.QueryRunRequest
import io.github.amichne.kast.protocol.contract.QueryScopeDocument
import io.github.amichne.kast.protocol.contract.QueryStepDocument
import io.github.amichne.kast.protocol.contract.QuerySymbolFieldDocument
import io.github.amichne.kast.protocol.contract.RelationKindDocument
import io.github.amichne.kast.protocol.contract.SymbolDiscoveryMatchDocument.EXACT_NAME
import io.github.amichne.kast.protocol.registry.PublicToolIdentity
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.encodeToJsonElement
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class PublicQueryLoweringTest {

    @Test
    fun `discovery preserves independently expected canonical scope fields and execution`() {
        val source =
            PublicToolSearchSource(
                text("payloadTarget"),
                declarationKinds = bounded(listOf(PublicToolDeclarationKinds.FUNCTION)),
                scope = PublicToolPackageScope(text("repro.payload"), false, bounded(listOf(text("main")))),
            )
        val input =
            PublicToolQuerySymbols(
                PublicToolRunAction(
                    source,
                    terminalStep =
                        PublicToolEmit(
                            PublicToolSymbolsOutput(
                                bounded(
                                    listOf(PublicToolFields.NAME, PublicToolFields.LOCATION, PublicToolFields.SIGNATURE)
                                )
                            )
                        ),
                )
            )
        val expected =
            QueryFromDocument.Symbols(
                QueryMatchDocument.Name(text("payloadTarget"), EXACT_NAME, EXCLUDE),
                QueryScopeDocument(
                    bounded(listOf(text("main"))),
                    null,
                    QueryPackageScopeDocument(text("repro.payload"), QueryContainmentDocument.DIRECT),
                ),
                bounded(listOf(QueryDeclarationKindDocument.FUNCTION)),
            )
        val admitted = admit(input)
        val run = (admitted.canonical as PublicToolCanonical.Query).request as QueryRunRequest.Run
        assertEquals(expected, run.from)
        assertEquals(emptyList<QueryStepDocument>(), run.steps.values)
        assertEquals(
            listOf(
                QuerySymbolFieldDocument.NAME,
                QuerySymbolFieldDocument.LOCATION,
                QuerySymbolFieldDocument.SIGNATURE,
            ),
            (run.output as QueryOutputDocument.Symbols).fields.values,
        )
        assertEquals(QueryExecutionModeDocument.RUNNER_CONTROLLED, run.executionMode)
        assertEquals(QueryRetentionModeDocument.DISCARD, run.retention)
    }

    @Test
    fun `exact reference and trace preserve canonical identity and relation order`() {
        val reference = text("exact:v5:NON_ISSUED_SCHEMA_ONLY")
        val source = PublicToolReferenceSource(bounded(listOf(reference)))
        val step = PublicToolExpandRelation(PublicToolRelation.CALLERS)
        val input = PublicToolQuerySymbols(PublicToolRunAction(source, bounded(listOf(step)), PublicToolTrace()))
        val run = ((admit(input).canonical as PublicToolCanonical.Query).request as QueryRunRequest.Run)
        assertEquals(
            QueryFromDocument.References(bounded(listOf(QueryReferenceDocument.ExactSymbol(reference)))),
            run.from,
        )
        assertEquals(
            listOf(
                QueryStepDocument.Related(RelationKindDocument.CALLERS, QueryExpansionScopeDocument.Workspace),
                QueryStepDocument.Trace(QueryExpansionScopeDocument.Workspace),
            ),
            run.steps.values,
        )
    }

    @Test
    fun `a declaration key lowers with its scope and a malformed key names its own field`() {
        val key = "v1:function:demo.Order.add:(kotlin/String)"
        val scope = PublicToolPackageScope(text("demo"), false, bounded(listOf(text("main"))))
        val output = PublicToolEmit(PublicToolSymbolsOutput(bounded(listOf(PublicToolFields.KEY))))
        val input =
            PublicToolQuerySymbols(
                PublicToolRunAction(PublicToolDeclarationKeySource(text(key), scope), terminalStep = output)
            )
        val run = (admit(input).canonical as PublicToolCanonical.Query).request as QueryRunRequest.Run
        assertEquals(
            QueryFromDocument.DeclarationKey(
                (DeclarationKeyDocument.parse(key) as Refinement.Refined).value,
                QueryScopeDocument(
                    bounded(listOf(text("main"))),
                    null,
                    QueryPackageScopeDocument(text("demo"), QueryContainmentDocument.DIRECT),
                ),
            ),
            run.from,
        )
        assertEquals(listOf(QuerySymbolFieldDocument.KEY), (run.output as QueryOutputDocument.Symbols).fields.values)

        val malformed =
            PublicToolQuerySymbols(
                PublicToolRunAction(PublicToolDeclarationKeySource(text("v1:function:demo.add")), terminalStep = output)
            )
        assertEquals(
            Refinement.Rejected(
                PublicToolInputFailure.Parameter(
                    PublicToolParameter.SOURCE_DECLARATION_KEY,
                    PublicToolRule.DECLARATION_KEY,
                )
            ),
            PublicToolContract.admit(PublicToolIdentity.QUERY_SYMBOLS, Json.encodeToJsonElement(malformed)),
        )
    }

    @Test
    fun `an unknown request field rejects`() {
        val unknown =
            UnknownQueryEnvelope(
                UnknownQueryRequest("RUN", PublicToolLocationSource(text("Fixture.kt"), 0), PublicToolEmit(), true)
            )
        assertEquals(
            Refinement.Rejected(PublicToolInputFailure.SchemaRejected),
            PublicToolContract.admit(
                PublicToolIdentity.QUERY_SYMBOLS,
                Json.encodeToJsonElement(UnknownQueryEnvelope.serializer(), unknown),
            ),
        )
    }

    @Test
    fun `an encoded request is admitted again as the same canonical request`() {
        val input =
            PublicToolQuerySymbols(
                PublicToolRunAction(
                    PublicToolLocationSource(text("Fixture.kt"), 0),
                    terminalStep = PublicToolEmit(),
                    executionBudget = PublicToolRunExecutionBudget(maxReturnedBytes = 4096),
                )
            )
        val admitted = admit(input)
        val encoded = PublicToolContract.encode(admitted)
        val readmitted = PublicToolContract.admit(PublicToolIdentity.QUERY_SYMBOLS, encoded)
        assertTrue(readmitted is Refinement.Refined)
        assertEquals(admitted.canonical, (readmitted as Refinement.Refined).value.canonical)
    }

    private fun admit(input: PublicToolQuerySymbols): AdmittedPublicTool =
        (PublicToolContract.admit(
                PublicToolIdentity.QUERY_SYMBOLS,
                Json.encodeToJsonElement(PublicToolQuerySymbols.serializer(), input),
            ) as Refinement.Refined)
            .value

    private fun text(value: String): ProtocolText = (ProtocolText.parse(value) as Refinement.Refined).value

    private fun <T> bounded(values: List<T>): BoundedProtocolList<T> =
        (BoundedProtocolList.create(values) as Refinement.Refined).value
}

@Serializable private data class UnknownQueryEnvelope(val request: UnknownQueryRequest)

@Serializable
private data class UnknownQueryRequest(
    val type: String,
    val source: PublicToolSource,
    @SerialName("terminal_step") val terminalStep: PublicToolTerminalStep,
    val unknown: Boolean,
)
