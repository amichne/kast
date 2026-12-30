package io.github.amichne.kast.cli

import com.networknt.schema.InputFormat
import com.networknt.schema.Schema
import com.networknt.schema.SchemaRegistry
import com.networknt.schema.SpecificationVersion
import io.github.amichne.kast.evidence.read.ReadRootSyntax
import io.github.amichne.kast.evidence.read.fixtures.readTestGeneration
import io.github.amichne.kast.kernel.*
import io.github.amichne.kast.protocol.contract.*
import io.github.amichne.kast.protocol.contract.SourceQualifiedProgressDocument
import io.github.amichne.kast.protocol.contract.SourceTerminalReasonDocument
import io.github.amichne.kast.protocol.wire.presentation.CanonicalQueryCliDocuments
import io.github.amichne.kast.protocol.wire.presentation.CanonicalReadCliDocuments
import io.github.amichne.kast.protocol.wire.presentation.CanonicalSourceReadCliDocuments
import io.github.amichne.kast.protocol.wire.presentation.ProjectedOperationOutcome
import java.nio.file.FileSystems
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.*
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class LiveReadOutputSchemaTest {
    @Test
    fun `immutable schema preparation keeps validation results case owned`() {
        val other = LiveReadOutputSchemaTest()
        val document = Json.parseToJsonElement(completeEnvelope(CanonicalOperation.QUERY_RUN)).jsonObject
        assertAdmits(CanonicalOperation.QUERY_RUN, document)
        other.assertRejects(CanonicalOperation.QUERY_RUN, document.with("status", JsonPrimitive("invalid")))
        assertAdmits(CanonicalOperation.QUERY_RUN, document)
        assertTrue(
            outputSchema(CanonicalOperation.QUERY_RUN) !== outputSchema(CanonicalOperation.SOURCE_READ),
            "Distinct operation schemas must keep their identities",
        )
        assertTrue(
            outputSchema(CanonicalOperation.QUERY_RUN) === other.outputSchema(CanonicalOperation.QUERY_RUN),
            "Identical schema inputs must reuse their compiled preparation",
        )
    }

    @Test
    fun `source trace interpretation preserves required effect evidence in installed schemas`() {
        val steps = BoundedProtocolList.create(listOf<QueryStepDocument>(QueryStepDocument.Trace())).refined()
        val result =
            QueryRunResult(
                question = fixtureQueryQuestion().copy(steps = steps),
                items = empty(),
                failures = empty(),
                interpretation = QueryResultInterpretationDocument.SourceRelationships(),
            )
        for (detail in ToolOutputDetail.entries) {
            val document =
                CanonicalQueryCliDocuments.project(complete(CanonicalOperation.QUERY_RUN, live, result))
                    .document(detail)
            assertAdmits(CanonicalOperation.QUERY_RUN, document)
            val interpretation = document.getValue("interpretation").jsonObject
            assertEquals(JsonPrimitive("EVIDENCE_ONLY"), interpretation["callback_effects"])
            assertRejects(
                CanonicalOperation.QUERY_RUN,
                document.with("interpretation", interpretation.with("callback_effects", JsonPrimitive("COMPLETE"))),
            )
            assertRejects(
                CanonicalOperation.QUERY_RUN,
                document.with("interpretation", interpretation.with("callback_effects", JsonNull)),
            )
        }
    }

    @Test
    fun `every finite query reference rejection satisfies its installed schema`() {
        for (reason in QueryReferenceRejectionReason.entries) {
            val document =
                CanonicalQueryCliDocuments.project(
                        OperationOutcome.Rejected(QueryRunRejection.ReferenceRejected(offset(0), reason))
                    )
                    .document()
            assertAdmits(CanonicalOperation.QUERY_RUN, document)
            assertEquals(JsonPrimitive("REJECTED"), document["status"])
            val rejection = document.getValue("rejection").jsonObject
            assertEquals(JsonPrimitive("REFERENCE_REJECTED"), rejection["type"])
            assertEquals(JsonPrimitive("from.values[0]"), rejection["path"])
            assertRejects(
                CanonicalOperation.QUERY_RUN,
                document.with("rejection", rejection.with("reason", JsonPrimitive("unknown-authority"))),
            )
        }
    }

    @Test
    fun `every finite query execution rejection satisfies its installed schema`() {
        for (reason in QueryExecutionRejectionDocument.entries) {
            assertAdmits(
                CanonicalOperation.QUERY_RUN,
                CanonicalQueryCliDocuments.project(
                        OperationOutcome.Rejected(QueryRunRejection.ExecutionRejected(reason))
                    )
                    .document(),
            )
        }
    }

    private val live =
        EvidenceBasis.Live(
            ReadRootSyntax(FileSystems.getDefault())
                .decode(
                    "/workspace",
                    UUID.fromString("00000000-0000-0000-0000-000000000001"),
                    7,
                    LiveReadContentView.SAVED_PSI_COMMITTED,
                    1,
                )
                .refined()
        )
    private val published = EvidenceBasis.Published(readTestGeneration(7).refined())

    private companion object {
        val schemas = SchemaRegistry.withDefaultDialect(SpecificationVersion.DRAFT_2020_12)
        val compiledSchemas = ConcurrentHashMap<CanonicalOperation, Schema>()
    }

    @Test
    fun `all five actual complete projections satisfy their advertised published and live schemas`() {
        for (detail in ToolOutputDetail.entries) for (basis in listOf(published, live)) for ((operation, document) in
            completeDocuments(basis, detail)) {
            assertAdmits(operation, document)
            assertEquals(basis is EvidenceBasis.Live, document.containsKey("live"), operation.name)
        }
    }

    @Test
    fun `all five actual qualified projections retain compatible evidence`() {
        for (detail in ToolOutputDetail.entries) for (basis in listOf(published, live)) for ((operation, document) in
            qualifiedDocuments(basis, detail)) {
            assertAdmits(operation, document)
            assertEquals(JsonPrimitive("PARTIAL"), document["status"])
        }
    }

    @Test
    fun `live metadata is closed versioned and never a synthetic generation`() {
        for ((operation, document) in completeDocuments(live)) {
            assertRejects(operation, document.with("generation", JsonPrimitive(7)))
            assertRejects(operation, document.with("source_state", JsonPrimitive("fake")))
            val evidence = document.getValue("live").jsonObject
            for ((field, value) in
                listOf(
                    "root" to JsonPrimitive("relative"),
                    "host" to JsonPrimitive("unknown"),
                    "epoch" to JsonPrimitive(0),
                    "content_view" to JsonPrimitive("PUBLISHED"),
                    "version" to JsonPrimitive(2),
                    "generation" to JsonPrimitive(7),
                )) assertRejects(operation, document.with("live", evidence.with(field, value)))
        }
    }

    @Test
    fun `source schema rejects mixed or missing snapshot bases`() {
        val publishedDocuments = completeDocuments(published).toMap()
        for ((operation, document) in
            completeDocuments(live).filter { (operation) ->
                operation == CanonicalOperation.SOURCE_READ
            }) {
            val snapshot = snapshot(document)
            assertEquals(document["live"], snapshot["live"])
            assertRejects(operation, document.withSnapshot(snapshot.with("generation", JsonPrimitive(7))))
            assertRejects(
                operation,
                document.withSnapshot(snapshot.with("source_state", JsonPrimitive("fake"))),
            )
            val malformedJson = Json { ignoreUnknownKeys = true }
            val snapshotWithoutLive = malformedJson.decodeFromJsonElement<SourceSnapshotWithoutLive>(snapshot)
            assertRejects(operation, document.withSnapshot(Json.encodeToJsonElement(snapshotWithoutLive).jsonObject))
            val documentWithoutLive = malformedJson.decodeFromJsonElement<SourceDocumentWithoutLive>(document)
            assertRejects(operation, Json.encodeToJsonElement(documentWithoutLive).jsonObject)
            assertRejects(operation, publishedDocuments.getValue(operation).with("live", document.getValue("live")))
            assertRejects(
                operation,
                document.withSnapshot(snapshot(publishedDocuments.getValue(operation))),
            )
        }
    }

    @Test
    fun `every hosted operation admits only packaged pre-authority rejection shapes`() {
        val endpoint = Json.parseToJsonElement("""{"type":"HOST_REJECTED","failure":"DEADLINE_EXCEEDED"}""").jsonObject
        val hosted =
            Json.parseToJsonElement(
                    """{"schemaVersion":1,"outcome":"rejected","failure":"DIRTY_DOCUMENTS","detail":"saved content required","stage":"EPOCH_OBSERVATION"}"""
                )
                .jsonObject
        val operations =
            completeDocuments(live).map { it.first } +
                listOf(
                    CanonicalOperation.CHANGE_PLAN,
                    CanonicalOperation.CHANGE_APPLY,
                    CanonicalOperation.CHANGE_RECOVER,
                    CanonicalOperation.CHANGE_RESTORE,
                    CanonicalOperation.CHANGE_CLEANUP,
                    CanonicalOperation.INSPECTION_RUN,
                )
        for (operation in operations) {
            assertAdmits(operation, endpoint)
            assertAdmits(operation, hosted)
            assertRejects(operation, endpoint.with("failure", JsonPrimitive("UNKNOWN")))
            assertRejects(operation, hosted.with("failure", JsonPrimitive("UNKNOWN")))
            assertRejects(operation, hosted.with("outcome", JsonPrimitive("published")))
            assertRejects(operation, hosted.with("live", completeDocuments(live).first().second.getValue("live")))
        }
    }

    @Test
    fun `named source root rejection retains standalone referenced definitions`() {
        val hosted =
            Json.parseToJsonElement(
                    requireNotNull(javaClass.getResource("/live-read-schema/named-source-rejection.json")).readText()
                )
                .jsonObject
        val detail = hosted.getValue("detail").jsonObject
        val operations =
            completeDocuments(live).map { it.first } +
                listOf(
                    CanonicalOperation.CHANGE_PLAN,
                    CanonicalOperation.CHANGE_APPLY,
                    CanonicalOperation.CHANGE_RECOVER,
                    CanonicalOperation.CHANGE_RESTORE,
                    CanonicalOperation.CHANGE_CLEANUP,
                    CanonicalOperation.INSPECTION_RUN,
                )
        for (operation in operations) {
            assertAdmits(operation, hosted)
            assertRejects(operation, hosted.with("detail", detail.with("module", JsonNull)))
            assertRejects(operation, hosted.with("detail", detail.with("reason", JsonPrimitive("UNKNOWN_REASON"))))
        }
    }

    private fun completeDocuments(
        basis: EvidenceBasis,
        detail: ToolOutputDetail = ToolOutputDetail.VERBOSE,
    ): List<Pair<CanonicalOperation, JsonObject>> =
        listOf(
            CanonicalOperation.QUERY_RUN to
                CanonicalQueryCliDocuments.project(
                        complete(
                            CanonicalOperation.QUERY_RUN,
                            basis,
                            QueryRunResult(fixtureQueryQuestion(), empty(), empty()),
                        )
                    )
                    .document(detail),
            CanonicalOperation.SOURCE_READ to
                CanonicalSourceReadCliDocuments.project(
                        complete(CanonicalOperation.SOURCE_READ, basis, sourceResult(basis))
                    )
                    .document(detail),
            CanonicalOperation.DIAGNOSTIC_CHECK to
                CanonicalReadCliDocuments.projectDiagnostics(
                        complete(CanonicalOperation.DIAGNOSTIC_CHECK, basis, DiagnosticCheckResult(empty()))
                    )
                    .document(detail),
        )

    internal fun completeQueryDocument(): io.github.amichne.kast.protocol.wire.presentation.CanonicalJsonDocument =
        (CanonicalQueryCliDocuments.project(
                complete(CanonicalOperation.QUERY_RUN, live, QueryRunResult(fixtureQueryQuestion(), empty(), empty()))
            ) as ProjectedOperationOutcome.Complete)
            .document

    private fun qualifiedDocuments(
        basis: EvidenceBasis,
        detail: ToolOutputDetail = ToolOutputDetail.VERBOSE,
    ): List<Pair<CanonicalOperation, JsonObject>> =
        listOf(
            CanonicalOperation.QUERY_RUN to
                CanonicalQueryCliDocuments.project(
                        OperationOutcome.Qualified(
                            EvidenceEnvelope(
                                CanonicalOperation.QUERY_RUN.id,
                                basis,
                                QueryRunResult(fixtureQueryQuestion(), empty(), empty()),
                            ),
                            QueryRunQualification.create(
                                    QueryKnownMinimum.parse(0).refined(),
                                    listOf(QueryLimitationDocument.DISCOVERY_INCOMPLETE),
                                    io.github.amichne.kast.protocol.contract.QueryQualifiedProgressDocument
                                        .TerminalIncomplete(
                                            io.github.amichne.kast.protocol.contract.QueryTerminalReasonDocument
                                                .UPSTREAM_INCOMPLETE
                                        ),
                                )
                                .refined(),
                        )
                    )
                    .document(detail),
            CanonicalOperation.SOURCE_READ to
                CanonicalSourceReadCliDocuments.project(
                        OperationOutcome.Qualified(
                            EvidenceEnvelope(CanonicalOperation.SOURCE_READ.id, basis, sourceResult(basis)),
                            SourceReadQualification.create(
                                    SourceEntityCountDocument.parse(0).refined(),
                                    listOf(SourceReadLimitationDocument.WORK_LIMIT_REACHED),
                                    SourceQualifiedProgressDocument.TerminalIncomplete(
                                        SourceTerminalReasonDocument.UPSTREAM_INCOMPLETE
                                    ),
                                )
                                .refined(),
                        )
                    )
                    .document(detail),
            CanonicalOperation.DIAGNOSTIC_CHECK to
                CanonicalReadCliDocuments.projectDiagnostics(
                        OperationOutcome.Qualified(
                            EvidenceEnvelope(
                                CanonicalOperation.DIAGNOSTIC_CHECK.id,
                                basis,
                                DiagnosticCheckResult(empty()),
                            ),
                            DiagnosticCheckQualification.create(
                                    DiagnosticKnownCountDocument.parse(0).refined(),
                                    false,
                                    emptyList(),
                                    listOf(
                                        DiagnosticLimitationDocument(
                                            text("src/Example.kt"),
                                            DiagnosticLimitationReasonDocument.INDEXING,
                                        )
                                    ),
                                )
                                .refined(),
                        )
                    )
                    .document(detail),
        )

    fun sourceResult(basis: EvidenceBasis): SourceReadResult {
        val snapshot =
            SourceSnapshotDocument(
                text("/workspace"),
                when (basis) {
                    is EvidenceBasis.Published ->
                        SourceSnapshotContextDocument.Published(basis.generation, text("source-state"))
                    is EvidenceBasis.Live -> SourceSnapshotContextDocument.Live(basis.evidence)
                },
                text("src/Empty.kt"),
                text("text-digest"),
                SourceCoordinateUnitDocument.UTF16_CODE_UNIT,
                SourceLengthDocument.parse(0).refined(),
            )
        val selection =
            SourceSelectionDocument(
                text("source-selector-v1:payload:digest"),
                SourceSelectionRangeDocument.create(offset(0), offset(0)).refined(),
            )
        return SourceReadResult(
            snapshot,
            SourceRegionDocument(SourceRegionKindDocument.FILE, selection),
            empty(),
            SourceTextProjectionDocument.NotRequested,
        )
    }

    /** Negative fixtures deliberately omit one required live evidence field. */
    @Serializable
    private data class SourceSnapshotWithoutLive(
        @SerialName("canonical_root") val canonicalRoot: String,
        val file: String,
        @SerialName("text_identity") val textIdentity: String,
        @SerialName("coordinate_unit") val coordinateUnit: String,
        val length: Int,
    )

    @Serializable
    private data class SourceDocumentWithoutLive(
        val operation: String,
        val status: String,
        val snapshot: JsonElement,
        val region: JsonElement,
        val entities: JsonElement,
        val text: JsonElement,
    )

    private fun snapshot(document: JsonObject): JsonObject = document.getValue("snapshot").jsonObject

    internal fun JsonObject.withSnapshot(snapshot: JsonObject): JsonObject = with("snapshot", snapshot)

    internal fun qualifiedEnvelope(operation: CanonicalOperation): String =
        qualifiedDocuments(published).first { it.first == operation }.second.toString()

    internal fun completeEnvelope(operation: CanonicalOperation): String =
        completeDocuments(published).first { it.first == operation }.second.toString()

    internal fun diagnosticEnvelopeWithMessage(message: String): String {
        val finding =
            DiagnosticDocument(
                severity = DiagnosticSeverityDocument.WARNING,
                code = text("LONG_MESSAGE"),
                message = text(message),
                location =
                    DiagnosticLocationDocument(
                        candidateSelector = text("candidate:diagnostic"),
                        file = text("src/A.kt"),
                        range = DiagnosticRangeDocument.create(offset(0), offset(0)).refined(),
                    ),
            )
        val result = DiagnosticCheckResult(BoundedProtocolList.create(listOf(finding)).refined())
        return CanonicalReadCliDocuments.projectDiagnostics(
                complete(CanonicalOperation.DIAGNOSTIC_CHECK, published, result)
            )
            .document()
            .toString()
    }

    internal fun assertAdmits(operation: CanonicalOperation, document: JsonObject) {
        val errors = validate(operation, document)
        assertTrue(errors.isEmpty(), "$operation rejected its emitted document: $errors")
    }

    internal fun assertRejects(operation: CanonicalOperation, document: JsonObject) =
        assertTrue(validate(operation, document).isNotEmpty(), "$operation admitted contradictory evidence: $document")

    private fun outputSchema(operation: CanonicalOperation) =
        compiledSchemas.computeIfAbsent(operation) {
            schemas.getSchema(installedSemanticResultSchema(it).toString())
        }

    private fun validate(operation: CanonicalOperation, document: JsonObject) =
        outputSchema(operation)
            .validate(
                // The installed schema describes what Control prints: a Host read rejection in its public spelling.
                io.github.amichne.kast.cli.rpc.publicHostedReadSpelling(document).toString(),
                InputFormat.JSON,
            )

    internal fun ProjectedOperationOutcome.document(detail: ToolOutputDetail = ToolOutputDetail.VERBOSE): JsonObject =
        when (this) {
                is ProjectedOperationOutcome.Complete -> document
                is ProjectedOperationOutcome.Qualified -> document
                is ProjectedOperationOutcome.Rejected -> document
            }
            .present(detail)
            .value
            .let(Json::parseToJsonElement)
            .jsonObject

    private fun <R> complete(operation: CanonicalOperation, basis: EvidenceBasis, result: R) =
        OperationOutcome.Complete(EvidenceEnvelope(operation.id, basis, result))

    internal fun JsonObject.with(key: String, value: JsonElement) = JsonObject(this + (key to value))

    private fun text(value: String) = ProtocolText.parse(value).refined()

    private fun offset(value: Int) = ProtocolOffset.parse(value).refined()

    private fun <T> empty(): BoundedProtocolList<T> = BoundedProtocolList.create(emptyList<T>()).refined()

    internal fun <T, F> Refinement<T, F>.refined(): T = (this as Refinement.Refined).value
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
