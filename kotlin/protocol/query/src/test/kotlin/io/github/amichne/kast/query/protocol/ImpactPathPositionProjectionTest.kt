package io.github.amichne.kast.query.protocol

import io.github.amichne.kast.kernel.ElapsedTimeLimitMillis
import io.github.amichne.kast.kernel.Refinement
import io.github.amichne.kast.kernel.ResourceBudget
import io.github.amichne.kast.kernel.ResultLimit
import io.github.amichne.kast.kernel.WorkUnitLimit
import io.github.amichne.kast.protocol.contract.ImpactPathDocument
import io.github.amichne.kast.query.contract.QueryImpactFlowSemantics
import io.github.amichne.kast.query.contract.QueryImpactLedger
import io.github.amichne.kast.query.contract.QueryImpactPath
import io.github.amichne.kast.query.contract.QueryImpactPlacements
import io.github.amichne.kast.query.contract.QueryImpactProducer
import io.github.amichne.kast.query.contract.QueryImpactRepresentation
import io.github.amichne.kast.query.contract.QueryImpactStep
import io.github.amichne.kast.query.contract.QueryImpactTerminal
import io.github.amichne.kast.relation.contract.RelationBudget
import io.github.amichne.kast.relation.contract.RelationByteLimit
import io.github.amichne.kast.relation.contract.RelationEndpoint
import io.github.amichne.kast.relation.contract.RelationMeaning
import io.github.amichne.kast.relation.contract.RelationRequest
import io.github.amichne.kast.relation.contract.RelationSearchBoundary
import io.github.amichne.kast.relation.contract.RelationWorkCount
import io.github.amichne.kast.relation.contract.ValueFlowObligation
import io.github.amichne.kast.relation.contract.ValueFlowStep
import io.github.amichne.kast.relation.contract.ValueFlowTerminal
import io.github.amichne.kast.relation.contract.ValueFlowUnsupportedCause
import io.github.amichne.kast.relation.contract.ValueRole
import io.github.amichne.kast.relation.contract.ValueSitePlacement
import io.github.amichne.kast.relation.contract.ValueSitePlacementFailure
import io.github.amichne.kast.relation.contract.ValueSitePlacementRead
import io.github.amichne.kast.relation.contract.ValueSourcePosition
import io.github.amichne.kast.relation.contract.ValueTransfer
import io.github.amichne.kast.relation.contract.ValueTransferKind
import io.github.amichne.kast.symbol.contract.SymbolSelector
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonObject
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test

/** The Host's positions reach each value path document beside the site ranges they place. */
class ImpactPathPositionProjectionTest {
    private val f = ImpactPathProjectionFixture()
    private val binding = f.site(50, 60, ValueRole.LocalBinding)
    private val edge = ValueTransfer.fromCompiler(f.producer, binding, ValueTransferKind.LOCAL_BINDING).refined()
    private val obligation = ValueFlowObligation(binding, ValueFlowUnsupportedCause.EXTERNAL_CALL)
    private val domain =
        RelationRequest.start(
            (f.owner as RelationEndpoint.Resolved).let { SymbolSelector.issue(it.lease, it.scope, it.evidence) },
            RelationMeaning.References,
            RelationBudget(
                ResourceBudget(
                    ResultLimit.parse(20).refined(),
                    WorkUnitLimit.parse(100).refined(),
                    ElapsedTimeLimitMillis.parse(1000).refined(),
                ),
                RelationByteLimit.parse(100000).refined(),
            ),
            RelationSearchBoundary.WORKSPACE_EXPANSION,
        )
    private val path =
        QueryImpactPath.fromEvidence(
                f.producer,
                listOf(QueryImpactStep.Compiler(edge)),
                QueryImpactRepresentation.NotModeled,
                QueryImpactTerminal.Unresolved.Flow(obligation),
            )
            .refined()
    private val ledger =
        QueryImpactLedger.fromEvidence(
                listOf(f.producer),
                domain.boundary,
                QueryImpactFlowSemantics.KOTLIN_FORWARD_V1,
                emptyList(),
                emptyList(),
                listOf(
                    observation(f.producer, listOf(edge), emptyList(), ValueFlowTerminal.SupportedDomainExhausted),
                    observation(binding, emptyList(), listOf(obligation), ValueFlowTerminal.Unresolved),
                ),
                listOf(path),
                originalProducers = listOf(QueryImpactProducer.admit(f.producer, f.call).refined()),
            )
            .refined()

    @Test
    fun `each site a path names carries the Host line and column beside its range`() {
        val request = QueryImpactPlacements.requests(ledger.paths).single()
        val placed =
            ValueSitePlacementRead.Placed.of(
                request,
                mapOf(
                    f.producer.range to ValueSitePlacement(position(3, 9), position(3, 19)),
                    binding.range to ValueSitePlacement(position(4, 5), position(4, 15)),
                ),
            )
        val document =
            path.impactDocument(ledger.withPlacements(QueryImpactPlacements.of(listOf(request to placed))).placements)
        assertEquals(
            Json.parseToJsonElement(
                """[
                {"file":"/workspace/File.kt","range":{"start":30,"end":40},
                 "placement":{"type":"PLACED","start":{"line":3,"column":9},"end":{"line":3,"column":19},
                              "column_unit":"UTF16_CODE_UNIT"}},
                {"file":"/workspace/File.kt","range":{"start":50,"end":60},
                 "placement":{"type":"PLACED","start":{"line":4,"column":5},"end":{"line":4,"column":15},
                              "column_unit":"UTF16_CODE_UNIT"}}
                ]"""
            ),
            positions(document),
        )
    }

    @Test
    fun `a site the Host could not place keeps the Host cause`() {
        val request = QueryImpactPlacements.requests(ledger.paths).single()
        val unplaced = ValueSitePlacementRead.Unplaced(ValueSitePlacementFailure.AUTHORITY_MOVED)
        val document =
            path.impactDocument(ledger.withPlacements(QueryImpactPlacements.of(listOf(request to unplaced))).placements)
        assertEquals(
            Json.parseToJsonElement(
                """[
                {"file":"/workspace/File.kt","range":{"start":30,"end":40},
                 "placement":{"type":"UNPLACED","cause":"AUTHORITY_MOVED"}},
                {"file":"/workspace/File.kt","range":{"start":50,"end":60},
                 "placement":{"type":"UNPLACED","cause":"AUTHORITY_MOVED"}}
                ]"""
            ),
            positions(document),
        )
    }

    @Test
    fun `a path the Host never placed says so for each site`() {
        val document = path.impactDocument(QueryImpactPlacements.NONE)
        assertEquals(
            Json.parseToJsonElement(
                """[
                {"file":"/workspace/File.kt","range":{"start":30,"end":40},
                 "placement":{"type":"UNPLACED","cause":"NOT_PLACED"}},
                {"file":"/workspace/File.kt","range":{"start":50,"end":60},
                 "placement":{"type":"UNPLACED","cause":"NOT_PLACED"}}
                ]"""
            ),
            positions(document),
        )
    }

    private fun positions(document: ImpactProjected<ImpactPathDocument>) =
        (Json.encodeToJsonElement(ImpactPathDocument.serializer(), document.refined()).jsonObject as JsonObject)
            .getValue("positions")

    private fun observation(
        source: io.github.amichne.kast.relation.contract.ValueSite,
        transfers: List<ValueTransfer>,
        obligations: List<ValueFlowObligation>,
        terminal: ValueFlowTerminal,
    ) =
        ValueFlowStep.fromCompiler(
                source,
                transfers,
                obligations,
                terminal,
                domain,
                RelationWorkCount.parse(1).refined(),
            )
            .refined()

    private fun position(line: Int, column: Int) = ValueSourcePosition.of(line, column).refined()

    private fun <S, F> Refinement<S, F>.refined(): S =
        when (this) {
            is Refinement.Refined -> value
            is Refinement.Rejected -> error(failure.toString())
        }
}
