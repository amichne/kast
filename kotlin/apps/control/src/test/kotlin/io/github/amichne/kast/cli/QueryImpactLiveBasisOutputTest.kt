@file:OptIn(kotlinx.serialization.ExperimentalSerializationApi::class)

package io.github.amichne.kast.cli

import io.github.amichne.kast.evidence.read.ReadRootSyntax
import io.github.amichne.kast.kernel.EvidenceBasis
import io.github.amichne.kast.kernel.EvidenceEnvelope
import io.github.amichne.kast.kernel.LiveReadContentView
import io.github.amichne.kast.kernel.OperationOutcome
import io.github.amichne.kast.kernel.Refinement
import io.github.amichne.kast.protocol.contract.BoundedProtocolList
import io.github.amichne.kast.protocol.contract.CanonicalOperation
import io.github.amichne.kast.protocol.contract.ImpactAccountingDocument
import io.github.amichne.kast.protocol.contract.ImpactContentViewDocument
import io.github.amichne.kast.protocol.contract.ImpactDeclarationReferenceDocument
import io.github.amichne.kast.protocol.contract.ImpactEvidenceRevisionDocument
import io.github.amichne.kast.protocol.contract.ImpactFlowUnsupportedDocument
import io.github.amichne.kast.protocol.contract.ImpactModelFormatDocument
import io.github.amichne.kast.protocol.contract.ImpactPathDocument
import io.github.amichne.kast.protocol.contract.ImpactPathTerminalDocument
import io.github.amichne.kast.protocol.contract.ImpactRepresentationEvidenceDocument
import io.github.amichne.kast.protocol.contract.ImpactSemanticBasisDocument
import io.github.amichne.kast.protocol.contract.ImpactSitePlacementDocument
import io.github.amichne.kast.protocol.contract.ImpactSitePlacementFailureDocument
import io.github.amichne.kast.protocol.contract.ImpactSitePositionDocument
import io.github.amichne.kast.protocol.contract.ImpactSourceRangeDocument
import io.github.amichne.kast.protocol.contract.ImpactValueRoleDocument
import io.github.amichne.kast.protocol.contract.ImpactValueSiteReferenceDocument
import io.github.amichne.kast.protocol.contract.ProtocolOffset
import io.github.amichne.kast.protocol.contract.ProtocolText
import io.github.amichne.kast.protocol.contract.QueryDiscoveryCountDocument
import io.github.amichne.kast.protocol.contract.QueryFromDocument
import io.github.amichne.kast.protocol.contract.QueryKnownMinimum
import io.github.amichne.kast.protocol.contract.QueryLimitationDocument
import io.github.amichne.kast.protocol.contract.QueryOutputDocument
import io.github.amichne.kast.protocol.contract.QueryQualifiedProgressDocument
import io.github.amichne.kast.protocol.contract.QueryQuestionDocument
import io.github.amichne.kast.protocol.contract.QueryResultItemDocument
import io.github.amichne.kast.protocol.contract.QueryRunFailure
import io.github.amichne.kast.protocol.contract.QueryRunQualification
import io.github.amichne.kast.protocol.contract.QueryRunResult
import io.github.amichne.kast.protocol.contract.QueryTerminalReasonDocument
import io.github.amichne.kast.protocol.contract.ToolOutputDetail
import io.github.amichne.kast.protocol.wire.presentation.CanonicalQueryCliDocuments
import io.github.amichne.kast.protocol.wire.presentation.ProjectedOperationOutcome
import java.nio.file.FileSystems
import java.util.UUID
import kotlinx.serialization.EncodeDefault
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test

/**
 * The CLI document states its live basis once; the wire keeps every basis. These fixtures prove no native semantics.
 */
class QueryImpactLiveBasisOutputTest {
    @Test
    fun `a document whose sites share its live basis states that basis once`() {
        val document = qualified(path(site(stated), site(stated)))

        assertEquals(1, Regex(HOST).findAll(document.toString()).count(), document.toString())
        assertEquals(HOST, (document.getValue("live").jsonObject.getValue("host") as JsonPrimitive).content)
        val bases = sitesBases(document)
        assertEquals(listOf(STATED, STATED), bases)
        LiveReadOutputSchemaTest().assertAdmits(CanonicalOperation.QUERY_RUN, document)
    }

    @Test
    fun `a site whose basis differs from the stated basis keeps its own basis`() {
        val document = qualified(path(site(stated), site(foreign)))

        val bases = sitesBases(document)
        assertEquals(STATED, bases.first())
        assertEquals(Json.encodeToJsonElement(ImpactSemanticBasisDocument.serializer(), foreign), bases.last())
        assertEquals(FOREIGN_HOST, bases.last().jsonObject.getValue("host").let { (it as JsonPrimitive).content })
        LiveReadOutputSchemaTest().assertAdmits(CanonicalOperation.QUERY_RUN, document)
    }

    @Test
    fun `the wire encoding of a live basis keeps every field`() {
        val encoded = Json.encodeToJsonElement(ImpactSemanticBasisDocument.serializer(), stated).jsonObject

        assertEquals(setOf("type", "root", "host", "epoch", "content_view", "reference_version"), encoded.keys)
        assertEquals(stated, Json.decodeFromJsonElement(ImpactSemanticBasisDocument.serializer(), encoded))
    }

    /** The producer basis, then the terminal site basis, of the single VALUE_PATH row. */
    private fun sitesBases(document: JsonObject): List<JsonElement> {
        val path = document.getValue("items").jsonArray.single().jsonObject.getValue("path").jsonObject
        val producer = path.getValue("producer").jsonObject
        val terminal = path.getValue("terminal").jsonObject.getValue("site").jsonObject
        return listOf(producer, terminal).map { it.getValue("enclosing").jsonObject.getValue("basis") }
    }

    private fun qualified(item: QueryResultItemDocument): JsonObject {
        val outcome: OperationOutcome<QueryRunResult, QueryRunQualification, QueryRunFailure> =
            OperationOutcome.Qualified(
                EvidenceEnvelope(CanonicalOperation.QUERY_RUN.id, live, result(item)),
                QueryRunQualification.create(
                        QueryKnownMinimum.parse(1).value(),
                        listOf(QueryLimitationDocument.IMPACT_COVERAGE_UNPROVEN),
                        QueryQualifiedProgressDocument.TerminalIncomplete(
                            QueryTerminalReasonDocument.UPSTREAM_INCOMPLETE
                        ),
                    )
                    .value(),
            )
        val projected = CanonicalQueryCliDocuments.project(outcome) as ProjectedOperationOutcome.Qualified
        return Json.parseToJsonElement(projected.document.present(ToolOutputDetail.VERBOSE).value).jsonObject
    }

    private fun result(item: QueryResultItemDocument) =
        QueryRunResult(
            QueryQuestionDocument(
                QueryFromDocument.Location(text("File.kt"), offset(0)),
                bounded(emptyList()),
                QueryOutputDocument.ValuePaths,
            ),
            bounded(listOf(item)),
            bounded(emptyList()),
            impactAccounting = ImpactAccountingDocument.EvidenceOnly(QueryDiscoveryCountDocument.parse(1).value()),
        )

    private fun path(producer: ImpactValueSiteReferenceDocument, stop: ImpactValueSiteReferenceDocument) =
        QueryResultItemDocument.ValuePath(
            ImpactPathDocument(
                producer,
                bounded(emptyList()),
                ImpactRepresentationEvidenceDocument.NotModeled,
                ImpactPathTerminalDocument.UnresolvedFlow(stop, ImpactFlowUnsupportedDocument.EXTERNAL_CALL),
                bounded(
                    listOf(
                        ImpactSitePositionDocument(
                            producer.enclosing.file,
                            producer.range,
                            ImpactSitePlacementDocument.Unplaced(ImpactSitePlacementFailureDocument.NOT_PLACED),
                        )
                    )
                ),
            )
        )

    private fun site(basis: ImpactSemanticBasisDocument) =
        ImpactValueSiteReferenceDocument(
            ImpactDeclarationReferenceDocument(
                basis,
                text("$ROOT/File.kt"),
                ImpactSourceRangeDocument(offset(0), offset(100)),
                text("canonical-signature-sha256-v1|" + "a".repeat(64)),
            ),
            ImpactSourceRangeDocument(offset(10), offset(11)),
            ImpactValueRoleDocument.ExpressionResult,
        )

    private fun basis(host: String) =
        ImpactSemanticBasisDocument.Live(
            text(ROOT),
            text(host),
            ImpactEvidenceRevisionDocument.parse(EPOCH).value(),
            ImpactContentViewDocument.SAVED_PSI_COMMITTED,
            ImpactModelFormatDocument.parse(1).value(),
        )

    private val stated = basis(HOST)
    private val foreign = basis(FOREIGN_HOST)
    private val live =
        EvidenceBasis.Live(
            ReadRootSyntax(FileSystems.getDefault())
                .decode(ROOT, UUID.fromString(HOST), EPOCH, LiveReadContentView.SAVED_PSI_COMMITTED, 1)
                .value()
        )

    private fun offset(raw: Int) = ProtocolOffset.parse(raw).value()

    private fun text(raw: String) = ProtocolText.parse(raw).value()

    private fun <T> bounded(values: List<T>) = BoundedProtocolList.create(values).value()

    private fun <T> Refinement<T, *>.value(): T = (this as Refinement.Refined).value

    private companion object {
        const val ROOT = "/workspace"
        const val HOST = "00000000-0000-0000-0000-000000000001"
        const val FOREIGN_HOST = "00000000-0000-0000-0000-000000000002"
        const val EPOCH = 3L
        val STATED: JsonElement = Json.encodeToJsonElement(StatedBasis.serializer(), StatedBasis())
    }

    /** The independent expected shape of a site basis that refers to the stated `live` basis. */
    @Serializable private data class StatedBasis(@EncodeDefault val type: String = "LIVE")
}
