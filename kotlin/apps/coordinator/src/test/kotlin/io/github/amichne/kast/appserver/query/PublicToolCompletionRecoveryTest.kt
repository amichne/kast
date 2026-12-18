package io.github.amichne.kast.appserver.query

import io.github.amichne.kast.kernel.OperationOutcome
import io.github.amichne.kast.kernel.Refinement
import io.github.amichne.kast.protocol.contract.BoundedProtocolList
import io.github.amichne.kast.protocol.contract.ImpactWitnessSectionDocument
import io.github.amichne.kast.protocol.contract.ProtocolOffset
import io.github.amichne.kast.protocol.contract.ProtocolText
import io.github.amichne.kast.protocol.contract.QueryCallbackFlowCauseDocument
import io.github.amichne.kast.protocol.contract.QueryCallbackGraphBoundaryDocument
import io.github.amichne.kast.protocol.contract.QueryCallbackGraphCauseDocument
import io.github.amichne.kast.protocol.contract.QueryCallbackGraphFailureDocument
import io.github.amichne.kast.protocol.contract.QueryCallbackGraphSubjectDocument
import io.github.amichne.kast.protocol.contract.QueryCallbackObservationOrigin
import io.github.amichne.kast.protocol.contract.QueryCompletionCauseDocument
import io.github.amichne.kast.protocol.contract.QueryCompletionCoverageDocument
import io.github.amichne.kast.protocol.contract.QueryCompletionEvidenceDocument
import io.github.amichne.kast.protocol.contract.QueryCompletionLimitationsDocument
import io.github.amichne.kast.protocol.contract.QueryContainmentDocument
import io.github.amichne.kast.protocol.contract.QueryDeclarationKindDocument
import io.github.amichne.kast.protocol.contract.QueryDirectoryScopeDocument
import io.github.amichne.kast.protocol.contract.QueryDiscoveryInclusionPolicyDocument
import io.github.amichne.kast.protocol.contract.QueryDiscoverySourcePolicyDocument
import io.github.amichne.kast.protocol.contract.QueryExpansionScopeDocument
import io.github.amichne.kast.protocol.contract.QueryFromDocument
import io.github.amichne.kast.protocol.contract.QueryInvocationStop
import io.github.amichne.kast.protocol.contract.QueryLimitationDocument
import io.github.amichne.kast.protocol.contract.QueryLocalDeclarationsDocument
import io.github.amichne.kast.protocol.contract.QueryMatchDocument
import io.github.amichne.kast.protocol.contract.QueryOutputDocument
import io.github.amichne.kast.protocol.contract.QueryPackageScopeDocument
import io.github.amichne.kast.protocol.contract.QueryQualifiedProgressDocument
import io.github.amichne.kast.protocol.contract.QueryQuestionDocument
import io.github.amichne.kast.protocol.contract.QueryReferenceDocument
import io.github.amichne.kast.protocol.contract.QueryResultCursor
import io.github.amichne.kast.protocol.contract.QueryResultItemDocument
import io.github.amichne.kast.protocol.contract.QueryResultReference
import io.github.amichne.kast.protocol.contract.QueryRunRejection
import io.github.amichne.kast.protocol.contract.QueryRunRequest
import io.github.amichne.kast.protocol.contract.QueryScopeDocument
import io.github.amichne.kast.protocol.contract.QueryStaticModelDocument
import io.github.amichne.kast.protocol.contract.QueryStepDocument
import io.github.amichne.kast.protocol.contract.QuerySymbolFieldDocument
import io.github.amichne.kast.protocol.contract.QueryTerminalReasonDocument
import io.github.amichne.kast.protocol.contract.RelationKindDocument
import io.github.amichne.kast.protocol.contract.SourceRangeDocument
import io.github.amichne.kast.protocol.contract.SymbolDiscoveryMatchDocument
import io.github.amichne.kast.protocol.contract.SymbolIdDocument
import io.github.amichne.kast.protocol.contract.SymbolKindDocument
import io.github.amichne.kast.protocol.registry.PublicToolIdentity
import io.github.amichne.kast.protocol.wire.presentation.CanonicalQueryCliDocuments
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertInstanceOf
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class PublicToolCompletionRecoveryTest {
    @Test
    fun `strict rejection next query is admitted by the actual public tool for every output`() {
        val symbols = QueryOutputDocument.Symbols(bounded(QuerySymbolFieldDocument.entries))
        val outputs =
            listOf(
                symbols,
                QueryOutputDocument.Occurrences,
                QueryOutputDocument.TraversalRecords,
                QueryOutputDocument.BindingRows,
                QueryOutputDocument.ValuePaths,
                QueryOutputDocument.ImpactWitness(ImpactWitnessSectionDocument.entries.first()),
            )
        for (output in outputs) {
            val question =
                QueryQuestionDocument(
                    QueryFromDocument.Location(text("Example.kt"), ProtocolOffset.parse(0).refined()),
                    bounded(emptyList()),
                    output,
                )
            val evidence = strictEvidence(question, emptyList())
            val next = evidence.getValue("nextQuery")
            val admitted =
                assertInstanceOf(
                        Refinement.Refined::class.java,
                        PublicToolContract.admit(PublicToolIdentity.QUERY_SYMBOLS, next),
                    )
                    .value as AdmittedPublicTool
            val canonical = (admitted.canonical as PublicToolCanonical.Query).request
            val read = assertInstanceOf(QueryRunRequest.ReadResult::class.java, canonical)
            assertEquals(resultReference(), read.result)
            assertEquals(QueryResultCursor.Start, read.cursor)
            assertEquals(output, read.output)
        }
    }

    @Test
    fun `incomplete exact name search suggests a query using only its proven declaration reference`() {
        val source =
            QueryFromDocument.Symbols(
                QueryMatchDocument.Name(
                    text("CacheManager"),
                    SymbolDiscoveryMatchDocument.EXACT_NAME,
                    QueryLocalDeclarationsDocument.EXCLUDE,
                ),
                QueryScopeDocument(bounded(listOf(text("main"))), null, null),
                bounded(listOf(QueryDeclarationKindDocument.CLASS)),
            )
        val output = QueryOutputDocument.Symbols(bounded(listOf(QuerySymbolFieldDocument.NAME)))
        val proven =
            QueryResultItemDocument.ExactSymbol(
                ref = QueryReferenceDocument.ExactSymbol(text("exact:v2:proven")),
                kind = SymbolKindDocument.CLASSLIKE,
                name = text("CacheManager"),
                location = null,
                signature = null,
                connections = bounded(emptyList()),
                symbolId = SymbolIdDocument.parse("sym:" + "A".repeat(43)).refined(),
            )
        val question = QueryQuestionDocument(source, bounded(emptyList()), output)
        val evidence = strictEvidence(question, listOf(proven))
        assertTrue(evidence.containsKey("seedQuery"), "Known declaration should avoid another broad search")
        val admitted =
            PublicToolContract.admit(PublicToolIdentity.QUERY_SYMBOLS, evidence.getValue("seedQuery"))
                as Refinement.Refined
        val run = (admitted.value.canonical as PublicToolCanonical.Query).request as QueryRunRequest.Run
        assertEquals(QueryFromDocument.References(bounded(listOf(proven.ref))), run.from)
        assertEquals(output, run.output)
        assertTrue(run.steps.values.isEmpty())
        assertFalse(strictEvidence(question, emptyList()).containsKey("seedQuery"))
        assertFalse(
            strictEvidence(
                    question.copy(
                        from =
                            QueryFromDocument.Location(
                                text("Example.kt"),
                                ProtocolOffset.parse(0).refined(),
                            )
                    ),
                    listOf(proven),
                )
                .containsKey("seedQuery")
        )
    }

    @Test
    fun `unproven callers suggest the source uses of the same exact symbols and domain`() {
        val refs =
            QueryFromDocument.References(bounded(listOf(QueryReferenceDocument.ExactSymbol(text("exact:v2:target")))))
        val callers = QueryStepDocument.Related(RelationKindDocument.CALLERS)
        val output = QueryOutputDocument.Symbols(bounded(listOf(QuerySymbolFieldDocument.NAME)))
        val question = QueryQuestionDocument(refs, bounded(listOf(callers)), output)
        val evidence = strictEvidence(question, emptyList(), unprovenCallbackGraph())
        assertTrue(evidence.containsKey("seedQuery"), "A caller without proof needs a route to its source uses")
        val admitted =
            PublicToolContract.admit(PublicToolIdentity.QUERY_SYMBOLS, evidence.getValue("seedQuery"))
                as Refinement.Refined
        val run = (admitted.value.canonical as PublicToolCanonical.Query).request as QueryRunRequest.Run
        assertEquals(refs, run.from)
        assertEquals(listOf(QueryStepDocument.Related(RelationKindDocument.REFERENCES)), run.steps.values)
        assertEquals(QueryOutputDocument.Occurrences, run.output)
    }

    @Test
    fun `unproven scoped callers keep the exact destination scope in their source uses`() {
        val refs =
            QueryFromDocument.References(bounded(listOf(QueryReferenceDocument.ExactSymbol(text("exact:v2:target")))))
        val output = QueryOutputDocument.Symbols(bounded(listOf(QuerySymbolFieldDocument.NAME)))
        val destinations =
            listOf(
                QueryExpansionScopeDocument.Sources(
                    sourceSets = bounded(listOf(text("main"))),
                    directory = null,
                    sourcePolicy = QueryDiscoverySourcePolicyDocument.PRODUCTION_ONLY,
                    generatedSources = QueryDiscoveryInclusionPolicyDocument.EXCLUDE,
                ),
                QueryExpansionScopeDocument.Sources(
                    directory =
                        QueryDirectoryScopeDocument(text("app/src/main/kotlin"), QueryContainmentDocument.DIRECT),
                    sourcePolicy = QueryDiscoverySourcePolicyDocument.PRODUCTION_AND_TEST,
                    generatedSources = QueryDiscoveryInclusionPolicyDocument.INCLUDE,
                    packageName = QueryPackageScopeDocument(text("sample.app"), QueryContainmentDocument.DESCENDANTS),
                ),
            )
        for (destination in destinations) {
            val callers = QueryStepDocument.Related(RelationKindDocument.CALLERS, destination)
            val question = QueryQuestionDocument(refs, bounded(listOf(callers)), output)
            val detail = strictDetail(question, emptyList(), unprovenCallbackGraph())
            val evidence = detail.getValue("evidence").jsonObject
            assertTrue(evidence.containsKey("seedQuery"), "A scoped caller without proof needs a route to its uses")
            val admitted =
                PublicToolContract.admit(PublicToolIdentity.QUERY_SYMBOLS, evidence.getValue("seedQuery"))
                    as Refinement.Refined
            val run = (admitted.value.canonical as PublicToolCanonical.Query).request as QueryRunRequest.Run
            assertEquals(refs, run.from)
            assertEquals(
                listOf(QueryStepDocument.Related(RelationKindDocument.REFERENCES, destination)),
                run.steps.values,
            )
            assertEquals(QueryOutputDocument.Occurrences, run.output)

            val dependency = detail.getValue("proofDependency").jsonObject
            assertEquals("PROOF_DEPENDENCY", dependency.getValue("role").jsonPrimitive.content)
            assertEquals("src/Zips.kt", callbackFile(dependency.getValue("evidence").jsonObject))
            val scoped = seedStep(evidence).getValue("expansionScope")
            assertEquals(scoped, dependency.getValue("destination"), "The destination is the one seedQuery keeps")
            val explanation = detail.getValue("explanation").jsonPrimitive.content
            assertTrue(explanation.contains("outside destination can be invoked by a declaration inside it"))
        }
    }

    @Test
    fun `a workspace caller question has no destination to separate from its proof dependency`() {
        val refs =
            QueryFromDocument.References(bounded(listOf(QueryReferenceDocument.ExactSymbol(text("exact:v2:target")))))
        val callers = QueryStepDocument.Related(RelationKindDocument.CALLERS)
        val output = QueryOutputDocument.Symbols(bounded(listOf(QuerySymbolFieldDocument.NAME)))
        val detail =
            strictDetail(
                QueryQuestionDocument(refs, bounded(listOf(callers)), output),
                emptyList(),
                unprovenCallbackGraph(),
            )
        assertFalse(detail.containsKey("proofDependency"))
        assertFalse(seedStep(detail.getValue("evidence").jsonObject).containsKey("expansionScope"))
        assertFalse(detail.getValue("explanation").jsonPrimitive.content.contains("destination"))
    }

    private fun seedStep(evidence: JsonObject): JsonObject =
        evidence
            .getValue("seedQuery")
            .jsonObject
            .getValue("request")
            .jsonObject
            .getValue("steps")
            .jsonArray
            .single()
            .jsonObject

    private fun callbackFile(subject: JsonObject): String =
        subject.getValue("occurrence").jsonObject.getValue("file").jsonPrimitive.content

    @Test
    fun `source uses are not suggested for another cause, relation, domain, or discovery`() {
        val refs =
            QueryFromDocument.References(bounded(listOf(QueryReferenceDocument.ExactSymbol(text("exact:v2:target")))))
        val callers = QueryStepDocument.Related(RelationKindDocument.CALLERS)
        val output = QueryOutputDocument.Symbols(bounded(listOf(QuerySymbolFieldDocument.NAME)))
        val question = QueryQuestionDocument(refs, bounded(listOf(callers)), output)
        val retainedSeed =
            QueryStepDocument.Related(RelationKindDocument.CALLERS, QueryExpansionScopeDocument.RetainedSeed)
        val withheld =
            listOf(
                question.copy(steps = bounded(listOf(QueryStepDocument.Related(RelationKindDocument.CALLEES)))),
                question.copy(steps = bounded(listOf(callers, callers))),
                question.copy(steps = bounded(listOf(retainedSeed))),
                question.copy(from = QueryFromDocument.Location(text("Example.kt"), ProtocolOffset.parse(0).refined())),
            )
        for (other in withheld) assertFalse(
            strictEvidence(other, emptyList(), unprovenCallbackGraph()).containsKey("seedQuery"),
            "$other must not gain a wider or different question",
        )
        assertFalse(strictEvidence(question, emptyList()).containsKey("seedQuery"))
    }

    private fun unprovenCallbackGraph(): QueryCompletionCauseDocument {
        val range = SourceRangeDocument.create(ProtocolOffset.parse(2).refined(), ProtocolOffset.parse(3).refined())
        val location = QueryCallbackGraphBoundaryDocument.from(text("src/Zips.kt"), range.refined())
        return QueryCompletionCauseDocument.CallbackGraphUnproven(
            QueryCallbackGraphFailureDocument(
                QueryCallbackGraphCauseDocument.Unavailable(QueryCallbackFlowCauseDocument.STORED_CALLBACK),
                QueryCallbackObservationOrigin.RELATION,
                ProtocolOffset.parse(0).refined(),
                ProtocolOffset.parse(0).refined(),
                QueryCallbackGraphSubjectDocument.Callback(location, location),
            )
        )
    }

    private fun strictEvidence(
        question: QueryQuestionDocument,
        rows: List<QueryResultItemDocument>,
        cause: QueryCompletionCauseDocument = QueryCompletionCauseDocument.IncompleteExecution,
    ): JsonObject = strictDetail(question, rows, cause).getValue("evidence").jsonObject

    private fun strictDetail(
        question: QueryQuestionDocument,
        rows: List<QueryResultItemDocument>,
        cause: QueryCompletionCauseDocument,
    ): JsonObject {
        val retained =
            QueryCompletionEvidenceDocument.Retained(
                resultReference(),
                bounded(rows),
                io.github.amichne.kast.protocol.contract.ProtocolOffset.parse(rows.size).let { it as io.github.amichne.kast.kernel.Refinement.Refined }.value,
                question,
            )
        val reason =
            QueryRunRejection.CompletionUnproven(
                model = QueryStaticModelDocument.COMPILER_RESOLVED_STATIC_V1,
                cause = cause,
                originalCoverage =
                    QueryCompletionCoverageDocument.Qualified(
                        ProtocolOffset.parse(rows.size).refined(),
                        QueryCompletionLimitationsDocument.from(listOf(QueryLimitationDocument.TIME_LIMIT_REACHED))
                            .refined(),
                        QueryQualifiedProgressDocument.TerminalIncomplete(
                            QueryTerminalReasonDocument.UPSTREAM_INCOMPLETE
                        ),
                    ),
                stop = QueryInvocationStop.TIME_LIMIT,
                evidence = retained,
            )
        val projected =
            CanonicalQueryCliDocuments.project(OperationOutcome.Rejected(reason))
                as io.github.amichne.kast.protocol.wire.presentation.ProjectedOperationOutcome.Rejected
        return Json.parseToJsonElement(projected.document.value)
            .jsonObject
            .getValue("rejection")
            .jsonObject
            .getValue("detail")
            .jsonObject
    }

    private fun resultReference() =
        QueryResultReference.parse("result:v1:00000000-0000-0000-0000-000000000001").refined()

    private fun text(raw: String) = ProtocolText.parse(raw).refined()

    private fun <V> bounded(values: List<V>) = BoundedProtocolList.create(values).refined()

    private fun <V> Refinement<V, *>.refined(): V = (this as Refinement.Refined).value
}
