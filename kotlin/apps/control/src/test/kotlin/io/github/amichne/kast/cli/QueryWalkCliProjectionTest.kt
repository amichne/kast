package io.github.amichne.kast.cli

import io.github.amichne.kast.evidence.read.fixtures.readTestGeneration
import io.github.amichne.kast.kernel.EvidenceBasis
import io.github.amichne.kast.kernel.EvidenceEnvelope
import io.github.amichne.kast.kernel.OperationOutcome
import io.github.amichne.kast.kernel.Refinement
import io.github.amichne.kast.protocol.contract.BoundedProtocolList
import io.github.amichne.kast.protocol.contract.CanonicalOperation
import io.github.amichne.kast.protocol.contract.ProtocolCount
import io.github.amichne.kast.protocol.contract.ProtocolText
import io.github.amichne.kast.protocol.contract.QueryExpandedFrontierDocument
import io.github.amichne.kast.protocol.contract.QueryItemFailureDocument
import io.github.amichne.kast.protocol.contract.QueryKnownMinimum
import io.github.amichne.kast.protocol.contract.QueryLimitationDocument
import io.github.amichne.kast.protocol.contract.QueryQualifiedProgressDocument
import io.github.amichne.kast.protocol.contract.QueryReferenceDocument
import io.github.amichne.kast.protocol.contract.QueryResultItemDocument
import io.github.amichne.kast.protocol.contract.QueryRunQualification
import io.github.amichne.kast.protocol.contract.QueryRunResult
import io.github.amichne.kast.protocol.contract.QueryTerminalReasonDocument
import io.github.amichne.kast.protocol.contract.QueryWalkCoverageDocument
import io.github.amichne.kast.protocol.contract.QueryWalkObservationDocument
import io.github.amichne.kast.protocol.contract.RelationKindDocument
import io.github.amichne.kast.protocol.contract.RelationLimitationDocument
import io.github.amichne.kast.protocol.contract.RelationOmissionDocument
import io.github.amichne.kast.protocol.contract.RelationOmissionLocationDocument
import io.github.amichne.kast.protocol.contract.RelationOmissionMeasurementDocument
import io.github.amichne.kast.protocol.contract.RelationProviderDocument
import io.github.amichne.kast.protocol.contract.TraversalDepthDocument
import io.github.amichne.kast.protocol.contract.TraversalExpansionRemainderDocument
import io.github.amichne.kast.protocol.contract.TraversalLimitationDocument
import io.github.amichne.kast.protocol.contract.TraversalPartialExpansionDocument
import io.github.amichne.kast.protocol.contract.TraversalProgressDocument
import io.github.amichne.kast.protocol.contract.TraversalStrategyDocument
import io.github.amichne.kast.protocol.wire.presentation.ProjectedOperationOutcome
import io.github.amichne.kast.protocol.wire.presentation.queryRunCliProjector
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test

class QueryWalkCliProjectionTest {
    @Test
    fun `qualified query walk preserves partial expansion and incomplete coverage in installed schema`() {
        val outcome = qualifiedWalk()
        val projected = queryRunCliProjector.project(outcome) as ProjectedOperationOutcome.Qualified
        val document = Json.parseToJsonElement(projected.document.value).jsonObject
        with(LiveReadOutputSchemaTest()) { assertAdmits(CanonicalOperation.QUERY_RUN, document) }
        val walk = document.getValue("walk_observations").jsonArray.single().jsonObject
        assertEquals("exact:v2:fixture-node", walk.getValue("subject").jsonPrimitive.content)
        assertEquals("2", walk.getValue("extent").jsonObject.getValue("maximum_depth").jsonPrimitive.content)
        assertEquals("1", walk.getValue("expanded_frontier").jsonPrimitive.content)
        assertEquals("TERMINAL_INCOMPLETE", walk.getValue("coverage").jsonObject.getValue("kind").jsonPrimitive.content)
        val expansion = walk.getValue("partial_expansions").jsonArray.single().jsonObject
        assertEquals("exact:v2:fixture-node", expansion.getValue("subject").jsonPrimitive.content)
        assertEquals("NOT_EXPLORED", expansion.getValue("remainder").jsonPrimitive.content)
        assertEquals("PAGE", expansion.getValue("scope").jsonPrimitive.content)
    }

    private fun qualifiedWalk(): OperationOutcome.Qualified<QueryRunResult, QueryRunQualification> {
        val exact = ProtocolText.parse("exact:v2:fixture-node").value()
        val partial = partialExpansion(exact)
        val observation =
            QueryWalkObservationDocument(
                QueryReferenceDocument.ExactSymbol(exact),
                RelationKindDocument.CALLERS,
                io.github.amichne.kast.protocol.contract.TraversalExtentDocument.ThroughDepth(
                    ProtocolCount.parse(2).value()
                ),
                QueryExpandedFrontierDocument.parse(1).value(),
                TraversalProgressDocument(1, 1, 0, 0),
                TraversalStrategyDocument.BreadthFirst,
                BoundedProtocolList.create(listOf(partial)).value(),
                QueryWalkCoverageDocument.terminalIncomplete(
                        listOf(TraversalLimitationDocument.ONE_HOP_INCOMPLETE),
                        listOf(RelationLimitationDocument.RESULT_LIMIT_REACHED),
                    )
                    .value(),
                requestedDomain =
                    io.github.amichne.kast.protocol.contract.QueryRelationRequestedDomainDocument.WORKSPACE,
                effectiveDomain = fixtureWalkDomain(),
                domainFingerprint =
                    io.github.amichne.kast.protocol.contract.QueryRelationDomainFingerprint.parse("1".repeat(64))
                        .value(),
            )
        val result =
            QueryRunResult(
                fixtureQueryQuestion(),
                BoundedProtocolList.create(emptyList<QueryResultItemDocument>()).value(),
                BoundedProtocolList.create(emptyList<QueryItemFailureDocument>()).value(),
                walkObservations = BoundedProtocolList.create(listOf(observation)).value(),
            )
        val outcome =
            OperationOutcome.Qualified(
                EvidenceEnvelope(
                    CanonicalOperation.QUERY_RUN.id,
                    EvidenceBasis.Published(readTestGeneration(1).value()),
                    result,
                ),
                walkQualification(),
            )
        return outcome
    }

    private fun partialExpansion(exact: ProtocolText): TraversalPartialExpansionDocument {
        return TraversalPartialExpansionDocument.create(
                exact,
                TraversalDepthDocument.parse(0).value(),
                listOf(RelationLimitationDocument.RESULT_LIMIT_REACHED),
                TraversalExpansionRemainderDocument.NOT_EXPLORED,
                knownMinimum = QueryKnownMinimum.parse(0).value(),
                omissions = unmeasuredPageOmissions(),
            )
            .value()
    }

    private fun walkQualification(): QueryRunQualification =
        QueryRunQualification.create(
                QueryKnownMinimum.parse(0).value(),
                listOf(QueryLimitationDocument.TRAVERSAL_INCOMPLETE),
                QueryQualifiedProgressDocument.TerminalIncomplete(QueryTerminalReasonDocument.UPSTREAM_INCOMPLETE),
            )
            .value()

    private fun unmeasuredPageOmissions(): BoundedProtocolList<RelationOmissionDocument> =
        BoundedProtocolList.create(
                listOf(
                    RelationOmissionDocument.create(
                            RelationProviderDocument.INTELLIJ_REFERENCES_V2,
                            RelationLimitationDocument.RESULT_LIMIT_REACHED,
                            RelationOmissionMeasurementDocument.UnmeasuredOnPage,
                            io.github.amichne.kast.protocol.contract.RelationOmissionSamplesDocument.complete(
                                    BoundedProtocolList.create(emptyList<RelationOmissionLocationDocument>()).value()
                                )
                                .value(),
                            io.github.amichne.kast.protocol.contract.RelationOmissionCauseDocument.Unattributed,
                        )
                        .value()
                )
            )
            .value()

    private fun <T, F> Refinement<T, F>.value(): T = (this as Refinement.Refined).value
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

private fun fixtureWalkDomain(): io.github.amichne.kast.protocol.contract.QueryRelationDomainDocument =
    io.github.amichne.kast.protocol.contract.QueryRelationDomainDocument(
        io.github.amichne.kast.protocol.contract.QuerySemanticScopeDocument.Workspace,
        io.github.amichne.kast.protocol.contract.QueryDiscoverySourcePolicyDocument.PRODUCTION_AND_TEST,
        io.github.amichne.kast.protocol.contract.QueryDiscoveryInclusionPolicyDocument.EXCLUDE,
        io.github.amichne.kast.protocol.contract.QueryDiscoveryInclusionPolicyDocument.EXCLUDE,
        io.github.amichne.kast.protocol.contract.QueryDiscoverySourceSetsDocument.All,
        null,
        null,
        (io.github.amichne.kast.protocol.contract.BoundedProtocolList.create(
                emptyList<io.github.amichne.kast.protocol.contract.QueryDeclarationKindDocument>()
            ) as io.github.amichne.kast.kernel.Refinement.Refined)
            .value,
    )
