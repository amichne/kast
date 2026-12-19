package io.github.amichne.kast.protocol.wire

import io.github.amichne.kast.evidence.read.ReadRootSyntax
import io.github.amichne.kast.kernel.*
import io.github.amichne.kast.protocol.contract.*
import java.nio.file.FileSystems
import java.util.UUID
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class CanonicalQueryWireBindingTest {
    @Test
    fun `query request round trip admits ref only symbol output`() {
        val request =
            QueryRunRequest.Run(
                from =
                    QueryFromDocument.References(
                        bounded(listOf(QueryReferenceDocument.ExactSymbol(text("exact:v2:opaque"))))
                    ),
                steps = bounded(emptyList()),
                output = QueryOutputDocument.Symbols(bounded(emptyList())),
                execution =
                    QueryExecutionDocument(
                        QueryExecutionKindDocument.EXHAUSTIVE,
                        QueryExecutionBudgetDocument.INTERACTIVE,
                    ),
            )

        val encoded = CanonicalOperationWireBindings.queryRun.encodeRequest(request)
        assertTrue(encoded is WireEncoding.Encoded)
        val decoded =
            CanonicalOperationWireBindings.queryRun.decodeRequest(
                WireRequestEnvelope.admit((encoded as WireEncoding.Encoded).document).admittedRequest()
            )
        assertEquals(request, (decoded as WireDecoding.Decoded).value)
    }

    @Test
    fun `query request round trip retains explicit enumeration and typed stages`() {
        val request =
            QueryRunRequest.Run(
                from =
                    QueryFromDocument.Symbols(
                        QueryDiscoveryDocument(
                            QueryMatchDocument.All,
                            QueryScopeDocument(
                                bounded(listOf(text("main"))),
                                QueryDirectoryScopeDocument(
                                    text("services/payments"),
                                    QueryContainmentDocument.DESCENDANTS,
                                ),
                                QueryPackageScopeDocument(
                                    text("com.acme.payments"),
                                    QueryContainmentDocument.DESCENDANTS,
                                ),
                            ),
                            bounded(listOf(QueryDeclarationKindDocument.CLASS)),
                        )
                    ),
                steps =
                    bounded(
                        listOf(
                            QueryStepDocument.Where(
                                QueryPredicateDocument.Visibility(bounded(listOf(QueryVisibilityDocument.PUBLIC)))
                            ),
                            QueryStepDocument.Related(RelationKindDocument.INHERITORS),
                            QueryStepDocument.Distinct,
                        )
                    ),
                output =
                    QueryOutputDocument.Symbols(
                        bounded(listOf(QuerySymbolFieldDocument.NAME, QuerySymbolFieldDocument.LOCATION))
                    ),
                execution =
                    QueryExecutionDocument(
                        QueryExecutionKindDocument.EXHAUSTIVE,
                        QueryExecutionBudgetDocument.INTERACTIVE,
                    ),
            )

        val encoded = CanonicalOperationWireBindings.queryRun.encodeRequest(request)
        assertTrue(encoded is WireEncoding.Encoded)
        val decoded =
            CanonicalOperationWireBindings.queryRun.decodeRequest(
                WireRequestEnvelope.admit((encoded as WireEncoding.Encoded).document).admittedRequest()
            )
        assertEquals(request, (decoded as WireDecoding.Decoded).value)
    }

    @Test
    fun `live complete evidence round trips without a published generation`() {
        val live =
            ReadRootSyntax(FileSystems.getDefault())
                .decode(
                    "/workspace",
                    UUID.fromString("b41c43b0-1f11-4ca9-9ec0-b6fc88cd31c4"),
                    7,
                    LiveReadContentView.SAVED_PSI_COMMITTED,
                    1,
                )
                .refinedValue()
        val outcome =
            OperationOutcome.Complete(
                EvidenceEnvelope(
                    CanonicalOperation.QUERY_RUN.id,
                    EvidenceBasis.Live(live),
                    QueryRunResult(fixtureQueryQuestion(), bounded(emptyList()), bounded(emptyList())),
                )
            )
        val encoded = CanonicalOperationWireBindings.queryRun.encodeOutcome(outcome) as WireEncoding.Encoded
        assertTrue(!encoded.document.contains("generation"))
        assertEquals(
            outcome,
            (CanonicalOperationWireBindings.queryRun.decodeOutcome(encoded.document) as WireDecoding.Decoded).value,
        )
        val ambiguous = encoded.document.replace("\"type\":\"COMPLETE\"", "\"type\":\"COMPLETE\",\"generation\":1")
        assertTrue(CanonicalOperationWireBindings.queryRun.decodeOutcome(ambiguous) is WireDecoding.Rejected)
    }

    @Test
    fun `exact query source window and row identity retain bounded wire evidence`() {
        val live = queryLiveEvidence()
        val source =
            QuerySourceWindowDocument(
                ProtocolSourceText.parse("fun payment() = 1\n").refinedValue(),
                SourceLineRangeDocument.parse(1, 1).refinedValue(),
            )
        val item =
            QueryResultItemDocument.ExactSymbol(
                QueryReferenceDocument.ExactSymbol(text("exact:v2:opaque")),
                SymbolKindDocument.FUNCTION,
                null,
                null,
                null,
                bounded(emptyList()),
                SymbolIdDocument.parse("sym:" + "A".repeat(43)).refinedValue(),
                source,
                QueryResultRowReference.parse("result-row:v1:00000000-0000-0000-0000-000000000002").refinedValue(),
            )
        val outcome =
            OperationOutcome.Complete(
                EvidenceEnvelope(
                    CanonicalOperation.QUERY_RUN.id,
                    EvidenceBasis.Live(live),
                    QueryRunResult(fixtureQueryQuestion(), bounded(listOf(item)), bounded(emptyList())),
                )
            )
        val encoded = CanonicalOperationWireBindings.queryRun.encodeOutcome(outcome) as WireEncoding.Encoded
        assertTrue(encoded.document.contains("\"source\":{\"text\":\"fun payment() = 1\\n\""))
        assertTrue(encoded.document.contains("\"row_id\":\"result-row:v1:00000000-0000-0000-0000-000000000002\""))
        assertEquals(
            outcome,
            (CanonicalOperationWireBindings.queryRun.decodeOutcome(encoded.document) as WireDecoding.Decoded).value,
        )
        val malformed = encoded.document.replace("\"start_inclusive\":1", "\"start_inclusive\":0")
        assertTrue(CanonicalOperationWireBindings.queryRun.decodeOutcome(malformed) is WireDecoding.Rejected)
        val wrongFamily =
            encoded.document.replace(
                "result-row:v1:00000000-0000-0000-0000-000000000002",
                "result:v1:00000000-0000-0000-0000-000000000002",
            )
        assertTrue(CanonicalOperationWireBindings.queryRun.decodeOutcome(wrongFamily) is WireDecoding.Rejected)
    }

    private fun queryLiveEvidence() =
        ReadRootSyntax(FileSystems.getDefault())
            .decode(
                "/workspace",
                UUID.fromString("b41c43b0-1f11-4ca9-9ec0-b6fc88cd31c4"),
                7,
                LiveReadContentView.SAVED_PSI_COMMITTED,
                1,
            )
            .refinedValue()

    private fun <Value, Failure> Refinement<Value, Failure>.refinedValue(): Value =
        when (this) {
            is Refinement.Refined -> value
            is Refinement.Rejected -> error(failure.toString())
        }

    private fun text(raw: String): ProtocolText =
        when (val value = ProtocolText.parse(raw)) {
            is Refinement.Refined -> value.value
            is Refinement.Rejected -> error(value.failure)
        }

    private fun <Value> bounded(values: List<Value>): BoundedProtocolList<Value> =
        when (val value = BoundedProtocolList.create(values)) {
            is Refinement.Refined -> value.value
            is Refinement.Rejected -> error(value.failure)
        }

    private fun WireRequestAdmission.admittedRequest(): AdmittedWireRequest =
        when (this) {
            is WireRequestAdmission.Admitted -> request
            is WireRequestAdmission.Rejected -> error(failure)
        }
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
