package io.github.amichne.kast.query.protocol

import io.github.amichne.kast.kernel.OperationOutcome
import io.github.amichne.kast.protocol.contract.ConventionSearchGapDocument
import io.github.amichne.kast.protocol.contract.QueryAcceptedCompletenessDocument
import io.github.amichne.kast.protocol.contract.QueryCompletionCauseDocument
import io.github.amichne.kast.protocol.contract.QueryCompletionEvidenceDocument
import io.github.amichne.kast.protocol.contract.QueryExpansionScopeDocument
import io.github.amichne.kast.protocol.contract.QueryLimitationDocument
import io.github.amichne.kast.protocol.contract.QueryResultInterpretationDocument
import io.github.amichne.kast.protocol.contract.QueryResultItemDocument
import io.github.amichne.kast.protocol.contract.QueryStepDocument
import io.github.amichne.kast.protocol.contract.ReadRecoveryAction
import io.github.amichne.kast.protocol.contract.RelationKindDocument
import io.github.amichne.kast.protocol.contract.RelationOmissionCauseDocument
import io.github.amichne.kast.protocol.contract.ToolOutputDetail
import io.github.amichne.kast.protocol.contract.recoveryAction
import io.github.amichne.kast.protocol.wire.presentation.CanonicalQueryCliDocuments
import io.github.amichne.kast.protocol.wire.presentation.ProjectedOperationOutcome
import io.github.amichne.kast.query.service.QueryNanoClock
import io.github.amichne.kast.query.service.QueryService
import io.github.amichne.kast.relation.contract.ConventionSearchGap
import io.github.amichne.kast.relation.contract.RelationAcceptedCompleteness
import io.github.amichne.kast.relation.contract.RelationBatch
import io.github.amichne.kast.relation.contract.RelationByteCount
import io.github.amichne.kast.relation.contract.RelationCompilation
import io.github.amichne.kast.relation.contract.RelationEndpoint
import io.github.amichne.kast.relation.contract.RelationFact
import io.github.amichne.kast.relation.contract.RelationLimitation
import io.github.amichne.kast.relation.contract.RelationOccurrence
import io.github.amichne.kast.relation.contract.RelationOmissionCause
import io.github.amichne.kast.relation.contract.RelationOmissionEvidence
import io.github.amichne.kast.relation.contract.RelationOmissionMeasurement
import io.github.amichne.kast.relation.contract.RelationOmissionSamples
import io.github.amichne.kast.relation.contract.RelationOperations
import io.github.amichne.kast.relation.contract.RelationProvenance
import io.github.amichne.kast.relation.contract.RelationReadResult
import io.github.amichne.kast.relation.contract.RelationRequest
import io.github.amichne.kast.relation.contract.RelationResultCount
import io.github.amichne.kast.relation.contract.RelationWorkCount
import io.github.amichne.kast.source.contract.SourceReadOperations
import io.github.amichne.kast.symbol.contract.ExactSymbolRequest
import io.github.amichne.kast.symbol.contract.SymbolDescription
import io.github.amichne.kast.symbol.contract.SymbolDescriptionResult
import io.github.amichne.kast.symbol.contract.SymbolDiscoveryOperations
import io.github.amichne.kast.symbol.contract.SymbolExactOperations
import io.github.amichne.kast.symbol.contract.SymbolResolutionRequest
import io.github.amichne.kast.symbol.contract.SymbolResolutionResult
import io.github.amichne.kast.traversal.contract.TraversalBudget
import io.github.amichne.kast.traversal.contract.TraversalByteLimit
import io.github.amichne.kast.traversal.contract.TraversalDepthLimit
import io.github.amichne.kast.traversal.contract.TraversalFrontierLimit
import io.github.amichne.kast.traversal.contract.TraversalOperations
import io.github.amichne.kast.workspace.contract.assumedImported
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertInstanceOf
import org.junit.jupiter.api.Test

/** A complete-only run that is known to be partial before its read refuses at once and names the next request. */
internal class KnownPartialRefusalQueryTest : AutomaticSymbolQueryCase() {
    private val hop = QueryStepDocument.Related(RelationKindDocument.CALLERS, QueryExpansionScopeDocument.RetainedSeed)
    private val compiled =
        RelationOmissionCauseDocument.ConventionSearch(ConventionSearchGapDocument.CompiledDeclaration)

    @Test
    fun `a complete-only run refuses before its read with the cause and the request that accepts a partial answer`() =
        runTest {
            val case = KnownPartial()
            val run = request.copy(steps = bounded(listOf(hop)))
            val rejection = completionRejection(case.protocol.execute(run, fixture.authority, budget, policy()))

            assertEquals(listOf(RelationAcceptedCompleteness.COMPLETE), case.accepted)
            val refused = assertInstanceOf(QueryCompletionEvidenceDocument.Refused::class.java, rejection.evidence)
            assertEquals(listOf(compiled), refused.omissions.values.map { it.evidence.cause })
            assertEquals(ReadRecoveryAction.RERUN_ACCEPTING_PARTIAL, rejection.recoveryAction())
            val rerun = refused.rerunRequest(run)
            assertEquals(QueryAcceptedCompletenessDocument.PARTIAL, rerun.acceptedCompleteness)
            assertEquals(run, rerun.copy(acceptedCompleteness = QueryAcceptedCompletenessDocument.COMPLETE))
        }

    @Test
    fun `the same run that accepts a partial answer returns its confirmed rows on a partial page with its gaps`() =
        runTest {
            val case = KnownPartial()
            val run =
                request.copy(
                    steps = bounded(listOf(hop)),
                    acceptedCompleteness = QueryAcceptedCompletenessDocument.PARTIAL,
                )
            val page = case.protocol.execute(run, fixture.authority, budget, policy()) as OperationOutcome.Qualified

            assertEquals(listOf(RelationAcceptedCompleteness.PARTIAL), case.accepted)
            assertEquals(
                listOf("CALLER"),
                page.evidence.payload.items.values.map { (it as QueryResultItemDocument.ExactSymbol).name?.value },
            )
            assertEquals(1, page.qualification.knownMinimum.value)
            assertEquals(
                listOf(QueryLimitationDocument.RELATION_INCOMPLETE, QueryLimitationDocument.STATIC_MODEL_UNPROVEN),
                page.qualification.limitations,
            )
            val interpretation =
                assertInstanceOf(
                    QueryResultInterpretationDocument.EvidenceOnly::class.java,
                    page.evidence.payload.interpretation,
                )
            assertEquals(QueryCompletionCauseDocument.IncompleteExecution, interpretation.cause)
            val completeness = publicCompleteness(page)
            assertEquals("PARTIAL", completeness.getValue("state").jsonPrimitive.content)
            assertEquals(
                listOf("NOT_EXHAUSTIVE", "OMISSIONS", "PARTIAL_REPLY"),
                completeness.getValue("gaps").jsonArray.map { it.jsonPrimitive.content },
            )
            assertEquals("NOT_PROVEN", completeness.getValue("absence").jsonPrimitive.content)
        }

    @Test
    fun `a complete-only run whose read is partial still rejects with its retained rows`() = runTest {
        val case = KnownPartial(refusesFirst = false)
        val rejection =
            completionRejection(
                case.protocol.execute(request.copy(steps = bounded(listOf(hop))), fixture.authority, budget, policy())
            )

        assertEquals(listOf(RelationAcceptedCompleteness.COMPLETE), case.accepted)
        val retained = retainedEvidence(rejection)
        assertEquals("CALLER", (retained.preview.values.single() as QueryResultItemDocument.ExactSymbol).name?.value)
        assertEquals(ReadRecoveryAction.READ_RETAINED_RESULT, rejection.recoveryAction())
    }

    /** The completeness object of a partial page as `kast query` prints it. */
    private fun publicCompleteness(page: QueryPublishedPage): JsonObject {
        val projected = CanonicalQueryCliDocuments.project(page) as ProjectedOperationOutcome.Qualified
        return Json.parseToJsonElement(projected.document.present(ToolOutputDetail.COMPACT).value)
            .jsonObject
            .getValue("completeness")
            .jsonObject
    }

    /**
     * The provider refuses a complete-only read and reads a partial one, as the native convention search does. With
     * [refusesFirst] false, it reads a partial answer for every acceptance.
     */
    private inner class KnownPartial(private val refusesFirst: Boolean = true) {
        val accepted = mutableListOf<RelationAcceptedCompleteness>()
        private val caller = RelationPagingFixture(fixture.authority, "CALLER").selector
        private val cause = RelationOmissionCause.ConventionSearch(ConventionSearchGap.CompiledDeclaration)
        private val service =
            QueryService(
                discovery = SymbolDiscoveryOperations { error("Unexpected discovery") },
                exact =
                    object : SymbolExactOperations {
                        override suspend fun resolve(request: SymbolResolutionRequest): SymbolResolutionResult =
                            error("Unexpected resolution")

                        override suspend fun describe(request: ExactSymbolRequest): SymbolDescriptionResult =
                            SymbolDescriptionResult.Described(SymbolDescription.from(request.selector))
                    },
                source = SourceReadOperations { error("Unexpected source read") },
                relations =
                    RelationOperations { child ->
                        accepted += child.acceptedCompleteness
                        val limitations = setOf(RelationLimitation.PROVIDER_INCOMPLETE)
                        val refuses =
                            refusesFirst && child.acceptedCompleteness == RelationAcceptedCompleteness.COMPLETE
                        val qualified =
                            if (refuses) RelationCompilation.qualifiedRefused(batch(child, emptyList()), limitations)
                            else
                                RelationCompilation.qualifiedTerminal(
                                    batch(child, listOf(confirmed(child))),
                                    limitations,
                                )
                        val read = qualified.refined()
                        RelationReadResult.Qualified(read.batch, read.coverage, assumedImported)
                    },
                traversal = TraversalOperations { error("Unexpected traversal") },
                traversalCeiling =
                    TraversalBudget(
                        budget.resources.bounded().resultLimit,
                        TraversalByteLimit.parse(100_000).refined(),
                        budget.resources.bounded().workUnitLimit,
                        budget.resources.bounded().elapsedTimeLimit,
                        TraversalDepthLimit.parse(1).refined(),
                        TraversalFrontierLimit.parse(1).refined(),
                        fixture.budget,
                    ),
                clock = QueryNanoClock { 0L },
            )
        val protocol = CanonicalQueryProtocol(service, fixture.references)

        private fun confirmed(child: RelationRequest): RelationFact =
            RelationFact.create(
                    child,
                    RelationEndpoint.subject(caller),
                    child.subject,
                    RelationOccurrence.fromBoundary(caller.file, 10, 11).refined(),
                    RelationProvenance.K2_AUTHORED_SOURCE,
                )
                .refined()

        private fun batch(child: RelationRequest, facts: List<RelationFact>): RelationBatch {
            val omission =
                RelationOmissionEvidence.fromObservedPage(
                        child.providerCursor.provider,
                        RelationLimitation.PROVIDER_INCOMPLETE,
                        RelationOmissionMeasurement.UnmeasuredOnPage,
                        RelationOmissionSamples.Empty,
                        cause,
                    )
                    .refined()
            return RelationBatch.create(
                    child,
                    facts,
                    RelationByteCount.parse(facts.sumOf { it.canonicalProjection().utf8Size() }).refined(),
                    RelationWorkCount.parse(facts.size.toLong()).refined(),
                    RelationResultCount.parse(facts.size).refined(),
                )
                .refined()
                .withOmissions(listOf(omission))
                .refined()
        }
    }
}
