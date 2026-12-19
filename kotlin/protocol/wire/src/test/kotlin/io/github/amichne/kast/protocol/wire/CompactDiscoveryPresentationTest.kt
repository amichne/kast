package io.github.amichne.kast.protocol.wire

import io.github.amichne.kast.kernel.EvidenceEnvelope
import io.github.amichne.kast.kernel.OperationOutcome
import io.github.amichne.kast.kernel.Refinement
import io.github.amichne.kast.protocol.contract.BoundedProtocolList
import io.github.amichne.kast.protocol.contract.CanonicalOperation
import io.github.amichne.kast.protocol.contract.ProtocolText
import io.github.amichne.kast.protocol.contract.QueryDiscoveryBlockDocument
import io.github.amichne.kast.protocol.contract.QueryDiscoveryCountDocument
import io.github.amichne.kast.protocol.contract.QueryDiscoveryNanosecondsDocument
import io.github.amichne.kast.protocol.contract.QueryDiscoveryObservationDocument
import io.github.amichne.kast.protocol.contract.QueryDiscoveryProgressDocument
import io.github.amichne.kast.protocol.contract.QueryExactFailureDocument
import io.github.amichne.kast.protocol.contract.QueryItemFailureDocument
import io.github.amichne.kast.protocol.contract.QueryReferenceDocument
import io.github.amichne.kast.protocol.contract.QueryRelationOmissionDocument
import io.github.amichne.kast.protocol.contract.RelationKindDocument
import io.github.amichne.kast.protocol.contract.RelationLimitationDocument
import io.github.amichne.kast.protocol.contract.RelationOmissionDocument
import io.github.amichne.kast.protocol.contract.RelationOmissionLocationDocument
import io.github.amichne.kast.protocol.contract.RelationOmissionMeasurementDocument
import io.github.amichne.kast.protocol.contract.RelationOmissionSamplesDocument
import io.github.amichne.kast.protocol.contract.RelationProviderDocument
import io.github.amichne.kast.protocol.contract.ToolOutputDetail
import io.github.amichne.kast.protocol.wire.presentation.AgentInterfaceDiscoveryFixture
import io.github.amichne.kast.protocol.wire.presentation.CanonicalJsonDocument
import io.github.amichne.kast.protocol.wire.presentation.CanonicalQueryCliDocuments
import io.github.amichne.kast.protocol.wire.presentation.ProjectedOperationOutcome
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class CompactDiscoveryPresentationTest {
    @Test
    fun `compact omits only the seven measurements from a nonzero discovery observation`() {
        val document = AgentInterfaceDiscoveryFixture.complete().document
        val full = json(document.present(ToolOutputDetail.VERBOSE))
        val compact = json(document.present(ToolOutputDetail.COMPACT))
        println("MVP_BASELINE_OR_CANDIDATE_COMPACT=" + document.present(ToolOutputDetail.COMPACT).value)
        println("MVP_VERBOSE=" + document.present(ToolOutputDetail.VERBOSE).value)
        assertMeasurementValues(observation(full), 100)
        assertSemanticObservation(observation(compact), "EXHAUSTED")
        assertEquals(semanticFields, observation(compact).keys, "Compact discovery leaked operational measurements")
        assertTrue(
            document.present(ToolOutputDetail.COMPACT).value.toByteArray().size < document.value.toByteArray().size
        )
    }

    @Test
    fun `measurement-only variants produce identical compact bytes and exact verbose values`() {
        for (project in
            listOf<(Long) -> CanonicalJsonDocument>(
                { AgentInterfaceDiscoveryFixture.complete(it).document },
                { AgentInterfaceDiscoveryFixture.qualified(it).document },
            )) {
            val documents =
                listOf(0L, 100L, 100000L).map { value ->
                    val document = project(value)
                    assertMeasurementValues(observation(json(document)), value)
                    document
                }
            val expected = documents.first().present(ToolOutputDetail.COMPACT).value
            for (document in documents) {
                assertEquals(expected, document.present(ToolOutputDetail.COMPACT).value)
                assertEquals(
                    expected.toByteArray(Charsets.UTF_8).toList(),
                    document.present(ToolOutputDetail.COMPACT).value.toByteArray(Charsets.UTF_8).toList(),
                )
                assertEquals(
                    document.value,
                    document.present(ToolOutputDetail.COMPACT).present(ToolOutputDetail.VERBOSE).value,
                )
            }
        }
    }

    @Test
    fun `declaration identities signatures and repeated occurrence descriptions keep all four rows`() {
        for (detail in ToolOutputDetail.entries) {
            val document = json(AgentInterfaceDiscoveryFixture.complete().document.present(detail))
            val rows = document.getValue("items").jsonArray.map { it.jsonObject }
            assertEquals(4, rows.size)
            assertEquals(
                listOf("EXACT_SYMBOL", "EXACT_SYMBOL", "OCCURRENCE", "OCCURRENCE"),
                rows.map { it.text("type") },
            )
            assertEquals(
                listOf(
                    "exact:v5:fixture-alpha",
                    "exact:v5:fixture-beta",
                    "exact:v5:fixture-alpha",
                    "exact:v5:fixture-alpha",
                ),
                rows.map { it.text("ref") },
            )
            assertEquals(
                (1..4).map { "result-row:v1:00000000-0000-0000-0000-00000000000$it" },
                rows.map { it.text("row_id") },
            )
            assertDeclarations(rows)
            assertOccurrences(rows)
            assertAuthority(document)
            assertEquals(
                listOf("NAME", "LOCATION", "SIGNATURE"),
                document
                    .getValue("question")
                    .jsonObject
                    .getValue("output")
                    .jsonObject
                    .getValue("fields")
                    .jsonArray
                    .map { it.jsonPrimitive.content },
            )
        }
    }

    @Test
    fun `exhausted resumable and blocked evidence-only pages keep semantic progress and required arrays`() {
        val variants =
            listOf(
                QueryDiscoveryProgressDocument.Exhausted to "EXHAUSTED",
                AgentInterfaceDiscoveryFixture.resumableProgress() to "RESUMABLE",
                QueryDiscoveryProgressDocument.Blocked(QueryDiscoveryBlockDocument.PARTITION_CAPACITY) to "BLOCKED",
            )
        for ((progress, kind) in variants) {
            val document =
                if (kind == "EXHAUSTED")
                    AgentInterfaceDiscoveryFixture.complete(progress = progress, evidenceOnly = true).document
                else AgentInterfaceDiscoveryFixture.qualified(progress = progress, evidenceOnly = true).document
            for (detail in ToolOutputDetail.entries) {
                val encoded = json(document.present(detail))
                assertEvidencePage(encoded, kind, detail)
            }
        }
    }

    @Test
    fun `empty observation arrays remain present when the result has no discovery evidence`() {
        val document =
            project(
                AgentInterfaceDiscoveryFixture.result(evidenceOnly = true)
                    .copy(discoveryObservations = QueryDiscoveryObservationDocument.Empty)
            )
        for (detail in ToolOutputDetail.entries) {
            val encoded = json(document.present(detail))
            for (field in
                listOf(
                    "items",
                    "walk_observations",
                    "reference_observations",
                    "discovery_observations",
                    "relation_observations",
                )) {
                assertEquals(emptyList<JsonElement>(), encoded.getValue(field).jsonArray, field)
            }
        }
    }

    @Test
    fun `verbose keeps each distinct admitted measurement in its original field`() {
        val original =
            AgentInterfaceDiscoveryFixture.observation()
                .copy(
                    examinedWorkUnits = QueryDiscoveryCountDocument.parse(11).value(),
                    inventoryFiles = QueryDiscoveryCountDocument.parse(13).value(),
                    reacquiredFiles = QueryDiscoveryCountDocument.parse(17).value(),
                    examinedLeaves = QueryDiscoveryCountDocument.parse(19).value(),
                    inventoryNanoseconds = QueryDiscoveryNanosecondsDocument.parse(23).value(),
                    declarationScanNanoseconds = QueryDiscoveryNanosecondsDocument.parse(29).value(),
                    projectionNanoseconds = QueryDiscoveryNanosecondsDocument.parse(31).value(),
                )
        val document =
            project(
                AgentInterfaceDiscoveryFixture.result()
                    .copy(discoveryObservations = BoundedProtocolList.create(listOf(original)).value())
            )
        assertEquals(
            listOf("11", "13", "17", "19", "23", "29", "31"),
            measurementFields.map { observation(json(document)).text(it) },
        )
        assertEquals(semanticFields, observation(json(document.present(ToolOutputDetail.COMPACT))).keys)
        assertEquals(document.value, document.present(ToolOutputDetail.COMPACT).present(ToolOutputDetail.VERBOSE).value)
    }

    @Test
    fun `nonempty failure and omission evidence survives compact projection without empty sample removal`() {
        val document = project(resultWithFailureAndOmission())
        for (detail in ToolOutputDetail.entries) {
            val encoded = json(document.present(detail))
            val failure = encoded.getValue("failures").jsonArray.single().jsonObject
            assertEquals(setOf("type", "ref", "reason"), failure.keys)
            assertEquals("EXACT_REFERENCE", failure.text("type"))
            assertEquals("exact:v5:fixture-alpha", failure.text("ref"))
            assertEquals("DECLARATION_MOVED_OR_CHANGED", failure.text("reason"))
            val omission = encoded.getValue("omissions").jsonArray.single().jsonObject
            assertEquals("exact:v5:fixture-alpha", omission.text("subject"))
            assertEquals("CALLERS", omission.text("relation"))
            val evidence = omission.getValue("evidence").jsonObject
            assertEquals("INTELLIJ_REFERENCES_V2", evidence.text("provider"))
            assertEquals("UNRESOLVED_TARGET", evidence.text("reason"))
            assertEquals("CHECK_DIAGNOSTICS", evidence.text("remediation"))
            assertEquals("UNMEASURED_ON_PAGE", evidence.getValue("measurement").jsonObject.text("type"))
            assertEquals("COMPLETE", evidence.getValue("samples").jsonObject.text("type"))
            assertEquals(
                emptyList<JsonElement>(),
                evidence.getValue("samples").jsonObject.getValue("locations").jsonArray,
            )
        }
    }

    @Test
    fun `rejected result preserves its finite recovery and has no fabricated observation`() {
        val document = AgentInterfaceDiscoveryFixture.rejected().document
        val compact = json(document.present(ToolOutputDetail.COMPACT))
        assertEquals(document.value, document.present(ToolOutputDetail.COMPACT).value)
        assertEquals("REJECTED", compact.text("status"))
        assertEquals("WORKSPACE_NOT_READY", compact.getValue("rejection").jsonObject.text("type"))
        assertEquals("WAIT_FOR_WORKSPACE", compact.text("next_action"))
        assertFalse("discovery_observations" in compact)
    }
}

private fun assertEvidencePage(encoded: JsonObject, kind: String, detail: ToolOutputDetail) {
    for (field in listOf("items", "walk_observations", "reference_observations", "relation_observations")) {
        assertEquals(emptyList<JsonElement>(), encoded.getValue(field).jsonArray, field)
    }
    assertEquals(1, encoded.getValue("discovery_observations").jsonArray.size)
    assertSemanticObservation(observation(encoded), kind)
    if (kind == "RESUMABLE") assertResumableProgress(observation(encoded).getValue("progress").jsonObject)
    if (kind == "BLOCKED")
        assertEquals(
            "PARTITION_CAPACITY",
            observation(encoded).getValue("progress").jsonObject.text("cause"),
        )
    if (kind != "EXHAUSTED") assertQualifiedRecovery(encoded)
    assertAuthority(encoded)
    assertEquals(
        if (kind == "EXHAUSTED") "true" else "false",
        encoded.getValue("coverage").jsonObject.text("exhaustive"),
    )
    assertEquals("0", encoded.getValue("page_progress").jsonObject.text("rows"))
    if (detail == ToolOutputDetail.COMPACT) {
        assertEquals(semanticFields, observation(encoded).keys)
        assertFalse("failures" in encoded)
        assertFalse("omissions" in encoded)
    } else {
        assertEquals(emptyList<JsonElement>(), encoded.getValue("failures").jsonArray)
        assertEquals(emptyList<JsonElement>(), encoded.getValue("omissions").jsonArray)
    }
}

private fun assertDeclarations(rows: List<JsonObject>) {
    for ((index, name) in listOf("alpha", "beta").withIndex()) {
        val row = rows[index]
        assertEquals(name, row.text("name"))
        assertEquals("FUNCTION", row.text("kind"))
        assertEquals("src/Fixture.kt", row.getValue("location").jsonObject.text("file"))
        assertRange(
            row.getValue("location").jsonObject.getValue("range").jsonObject,
            if (index == 0) 10 else 30,
        )
        val signature = row.getValue("signature").jsonObject
        assertEquals("FUNCTION", signature.text("type"))
        assertEquals("fixture.$name", signature.text("qualified_identity"))
        assertEquals(
            listOf("kotlin.String"),
            signature.getValue("value_parameters").jsonArray.map { it.jsonPrimitive.content },
        )
        assertEquals("0", signature.text("type_parameter_count"))
        assertEquals("ABSENT", signature.getValue("receiver").jsonObject.text("type"))
        assertEquals(emptyList<JsonElement>(), signature.getValue("context_receivers").jsonArray)
        assertEquals(emptyList<JsonElement>(), row.getValue("connections").jsonArray)
        assertFalse("matches" in row)
    }
}

private fun assertOccurrences(rows: List<JsonObject>) {
    for ((index, start) in listOf(50, 70).withIndex()) {
        val relation = rows[index + 2].getValue("relation").jsonObject
        assertEquals("CALLERS", relation.text("meaning"))
        assertEquals("beta", relation.getValue("source").jsonObject.text("name"))
        assertEquals("alpha", relation.getValue("target").jsonObject.text("name"))
        assertEquals("K2_AUTHORED_SOURCE", relation.text("provenance"))
        assertEquals("EXACT_COMPILER_CONFIRMED", relation.text("coverage"))
        val occurrence = relation.getValue("occurrence").jsonObject
        assertEquals("candidate:fixture:beta", occurrence.text("candidate_selector"))
        assertEquals("src/Fixture.kt", occurrence.text("file"))
        assertEquals(start.toString(), occurrence.getValue("range").jsonObject.text("start_inclusive"))
        assertEquals((start + 5).toString(), occurrence.getValue("range").jsonObject.text("end_exclusive"))
    }
}

private fun assertResumableProgress(actual: JsonObject) {
    assertEquals(
        setOf(
            "kind",
            "completed_files",
            "next_offset",
            "discovered_files",
            "pending_partitions",
            "retained_bytes",
        ),
        actual.keys,
    )
    assertEquals(
        listOf("2", "30", "5", "3", "512"),
        listOf(
                "completed_files",
                "next_offset",
                "discovered_files",
                "pending_partitions",
                "retained_bytes",
            )
            .map { actual.text(it) },
    )
}

private fun assertQualifiedRecovery(encoded: JsonObject) {
    val qualification = encoded.getValue("qualification").jsonObject
    assertEquals("4", qualification.text("known_minimum"))
    assertEquals(
        listOf("WORK_LIMIT_REACHED"),
        qualification.getValue("limitations").jsonArray.map { it.jsonPrimitive.content },
    )
    val recovery = qualification.getValue("progress").jsonObject
    assertEquals("RESUME", recovery.text("next_action"))
    assertEquals(
        AgentInterfaceDiscoveryFixture.CONTINUATION,
        recovery.getValue("checkpoint").jsonObject.text("token"),
    )
}

private fun resultWithFailureAndOmission(): io.github.amichne.kast.protocol.contract.QueryRunResult {
    val ref = QueryReferenceDocument.ExactSymbol(ProtocolText.parse("exact:v5:fixture-alpha").value())
    return AgentInterfaceDiscoveryFixture.result()
        .copy(
            failures =
                BoundedProtocolList.create(
                        listOf<QueryItemFailureDocument>(
                            QueryItemFailureDocument.ExactReference(
                                ref,
                                QueryExactFailureDocument.DECLARATION_MOVED_OR_CHANGED,
                            )
                        )
                    )
                    .value(),
            omissions =
                BoundedProtocolList.create(
                        listOf(
                            QueryRelationOmissionDocument(
                                ref,
                                RelationKindDocument.CALLERS,
                                RelationOmissionDocument.create(
                                        RelationProviderDocument.INTELLIJ_REFERENCES_V2,
                                        RelationLimitationDocument.UNRESOLVED_TARGET,
                                        RelationOmissionMeasurementDocument.UnmeasuredOnPage,
                                        RelationOmissionSamplesDocument.complete(
                                                BoundedProtocolList.create(
                                                        emptyList<RelationOmissionLocationDocument>()
                                                    )
                                                    .value()
                                            )
                                            .value(),
                                        io.github.amichne.kast.protocol.contract.RelationOmissionCauseDocument
                                            .Unattributed,
                                    )
                                    .value(),
                            )
                        )
                    )
                    .value(),
        )
}

private fun project(result: io.github.amichne.kast.protocol.contract.QueryRunResult): CanonicalJsonDocument =
    (CanonicalQueryCliDocuments.project(
            OperationOutcome.Complete(
                EvidenceEnvelope(
                    CanonicalOperation.QUERY_RUN.id,
                    AgentInterfaceDiscoveryFixture.basis(),
                    result,
                )
            )
        ) as ProjectedOperationOutcome.Complete)
        .document

private fun <T> Refinement<T, *>.value(): T =
    when (this) {
        is Refinement.Refined -> value
        is Refinement.Rejected -> error("Invalid characterization fixture: $failure")
    }

private fun assertSemanticObservation(actual: JsonObject, progress: String) {
    val universe = actual.getValue("universe").jsonObject
    assertEquals(
        setOf(
            "declaration_language",
            "match",
            "declaration_kinds",
            "source_policy",
            "generated_sources",
            "libraries",
            "source_sets",
            "directory",
            "package_name",
        ),
        universe.keys,
    )
    assertEquals("KOTLIN_AND_JAVA", universe.text("declaration_language"))
    assertEquals("ALL", universe.getValue("match").jsonObject.text("type"))
    assertEquals(
        listOf("FUNCTION"),
        universe.getValue("declaration_kinds").jsonArray.map { it.jsonPrimitive.content },
    )
    assertEquals("PRODUCTION_ONLY", universe.text("source_policy"))
    assertEquals("EXCLUDE", universe.text("generated_sources"))
    assertEquals("EXCLUDE", universe.text("libraries"))
    assertEquals("EXACT", universe.getValue("source_sets").jsonObject.text("kind"))
    assertEquals(
        listOf("main"),
        universe.getValue("source_sets").jsonObject.getValue("names").jsonArray.map { it.jsonPrimitive.content },
    )
    assertEquals("src", universe.getValue("directory").jsonObject.text("path"))
    assertEquals("DESCENDANTS", universe.getValue("directory").jsonObject.text("containment"))
    assertEquals("fixture", universe.getValue("package_name").jsonObject.text("name"))
    assertEquals("DIRECT", universe.getValue("package_name").jsonObject.text("containment"))
    assertEquals("FILE_SOURCE_V3", actual.text("ordering"))
    assertEquals(progress, actual.getValue("progress").jsonObject.text("kind"))
    assertEquals(
        if (progress == "EXHAUSTED") emptyList<String>() else listOf("WORK_LIMIT_REACHED"),
        actual.getValue("observed_stops").jsonArray.map { it.jsonPrimitive.content },
    )
}

private fun assertAuthority(document: JsonObject) {
    val live = document.getValue("live").jsonObject
    assertEquals(setOf("root", "host", "epoch", "content_view", "version"), live.keys)
    assertEquals("/workspace", live.text("root"))
    assertEquals(AgentInterfaceDiscoveryFixture.HOST, live.text("host"))
    assertEquals("7", live.text("epoch"))
    assertEquals("SAVED_PSI_COMMITTED", live.text("content_view"))
    assertEquals("1", live.text("version"))
    assertEquals("RETAINED", document.getValue("retention").jsonObject.text("kind"))
    assertEquals(AgentInterfaceDiscoveryFixture.RESULT, document.getValue("retention").jsonObject.text("reference"))
    assertEquals("4", document.text("next_cursor"))
}

private fun assertRange(actual: JsonObject, start: Int) {
    assertEquals(start.toString(), actual.text("start_inclusive"))
    assertEquals((start + 10).toString(), actual.text("end_exclusive"))
}

private fun assertMeasurementValues(actual: JsonObject, value: Long) {
    assertEquals(semanticFields + measurementFields, actual.keys)
    for (field in measurementFields) assertEquals(value.toString(), actual.text(field), field)
}

private fun observation(document: JsonObject) =
    document.getValue("discovery_observations").jsonArray.single().jsonObject

private fun json(document: CanonicalJsonDocument) = Json.parseToJsonElement(document.value).jsonObject

private fun JsonObject.text(field: String) = getValue(field).jsonPrimitive.content

private val semanticFields = setOf("universe", "ordering", "progress", "observed_stops")
private val measurementFields =
    setOf(
        "examined_work_units",
        "inventory_files",
        "reacquired_files",
        "examined_leaves",
        "inventory_nanoseconds",
        "declaration_scan_nanoseconds",
        "projection_nanoseconds",
    )
