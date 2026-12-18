package io.github.amichne.kast.query.protocol

import io.github.amichne.kast.kernel.ElapsedTimeLimitMillis
import io.github.amichne.kast.kernel.Refinement
import io.github.amichne.kast.kernel.ResourceBudget
import io.github.amichne.kast.kernel.ResultLimit
import io.github.amichne.kast.kernel.WorkUnitLimit
import io.github.amichne.kast.protocol.contract.ImpactFindingDocument
import io.github.amichne.kast.protocol.contract.ImpactPathDocument
import io.github.amichne.kast.protocol.contract.QueryResultRowReference
import io.github.amichne.kast.query.contract.QueryHostReadLimit
import io.github.amichne.kast.query.contract.QueryImpactFlowSemantics
import io.github.amichne.kast.query.contract.QueryImpactLedger
import io.github.amichne.kast.query.contract.QueryImpactPath
import io.github.amichne.kast.query.contract.QueryImpactPlacementAnswer
import io.github.amichne.kast.query.contract.QueryImpactPlacements
import io.github.amichne.kast.query.contract.QueryImpactProducer
import io.github.amichne.kast.query.contract.QueryImpactRepresentation
import io.github.amichne.kast.query.contract.QueryImpactStep
import io.github.amichne.kast.query.contract.QueryImpactTerminal
import io.github.amichne.kast.query.contract.QueryImpactWitnessEntry
import io.github.amichne.kast.query.contract.QueryImpactWitnessSection
import io.github.amichne.kast.query.contract.QueryImpactWitnessView
import io.github.amichne.kast.relation.contract.RelationBudget
import io.github.amichne.kast.relation.contract.RelationByteLimit
import io.github.amichne.kast.relation.contract.RelationEndpoint
import io.github.amichne.kast.relation.contract.RelationMeaning
import io.github.amichne.kast.relation.contract.RelationRequest
import io.github.amichne.kast.relation.contract.RelationSearchBoundary
import io.github.amichne.kast.relation.contract.RelationWorkCount
import io.github.amichne.kast.relation.contract.ValueFlowExpressionKind
import io.github.amichne.kast.relation.contract.ValueFlowObligation
import io.github.amichne.kast.relation.contract.ValueFlowStep
import io.github.amichne.kast.relation.contract.ValueFlowTerminal
import io.github.amichne.kast.relation.contract.ValueFlowUnsupportedCause
import io.github.amichne.kast.relation.contract.ValueRole
import io.github.amichne.kast.relation.contract.ValueSitePlacement
import io.github.amichne.kast.relation.contract.ValueSitePlacementFailure
import io.github.amichne.kast.relation.contract.ValueSitePlacementRead
import io.github.amichne.kast.relation.contract.ValueSourceExcerpt
import io.github.amichne.kast.relation.contract.ValueSourcePosition
import io.github.amichne.kast.relation.contract.ValueTransfer
import io.github.amichne.kast.relation.contract.ValueTransferKind
import io.github.amichne.kast.symbol.contract.ExactDeclarationTextRange
import io.github.amichne.kast.symbol.contract.SymbolSelector
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test

/** The Host's positions reach each value path document beside the site ranges they place. */
class ImpactPathPositionProjectionTest {
    private val f = ImpactPathProjectionFixture()
    private val binding = f.site(50, 60, ValueRole.LocalBinding)
    private val edge = ValueTransfer.fromCompiler(f.producer, binding, ValueTransferKind.LOCAL_BINDING).refined()
    private val call = ExactDeclarationTextRange.parse(62, 72).refined()
    private val obligation =
        ValueFlowObligation.fromExpression(
                binding,
                ValueFlowUnsupportedCause.EXTERNAL_CALL,
                ValueFlowExpressionKind.fromCompiler("KtCallExpression").refined(),
                call,
            )
            .refined()
    /** The Host document: the producer call, the local binding and the external call where the path stops. */
    private val document =
        " ".repeat(200)
            .replaceRange(30, 40, "encrypt(x)")
            .replaceRange(50, 60, "val sealed")
            .replaceRange(62, 72, "assertThat")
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
    fun `each site a path names and its stop expression carry the Host line, column and excerpt`() {
        val request = QueryImpactPlacements.requests(ledger.paths).single()
        assertEquals(listOf(f.producer.range, binding.range, call), request.ranges)
        val placed =
            ValueSitePlacementRead.Placed.of(
                request,
                mapOf(
                    f.producer.range to placement(f.producer.range, position(3, 9), position(3, 19)),
                    binding.range to placement(binding.range, position(4, 5), position(4, 15)),
                    call to placement(call, position(4, 17), position(4, 27)),
                ),
                RelationWorkCount.parse(4).refined(),
            )
        val document =
            path.impactDocument(
                ledger
                    .withPlacements(
                        QueryImpactPlacements.of(listOf(request to QueryImpactPlacementAnswer.Read(placed)))
                    )
                    .placements
            )
        assertEquals(
            expected("placed"),
            positions(document),
        )
    }

    @Test
    fun `a finding names its last edge, what it misses and where the Host places each of its places`() {
        val request = QueryImpactPlacements.requests(ledger.paths).single()
        val placed =
            ValueSitePlacementRead.Placed.of(
                request,
                mapOf(
                    f.producer.range to placement(f.producer.range, position(3, 9), position(3, 19)),
                    binding.range to placement(binding.range, position(4, 5), position(4, 15)),
                    call to placement(call, position(4, 17), position(4, 27)),
                ),
                RelationWorkCount.parse(4).refined(),
            )
        val placements = QueryImpactPlacements.of(listOf(request to QueryImpactPlacementAnswer.Read(placed)))
        val view =
            QueryImpactWitnessView.create(ledger.withPlacements(placements), QueryImpactWitnessSection.FINDINGS, 0, 1)
                .refined()
        val finding = (view.entries.single().evidence as QueryImpactWitnessEntry.Finding).finding
        val document =
            finding.findingDocument(
                QueryResultRowReference.parse("result-row:v1:00000000-0000-0000-0000-000000000001").refined(),
                view.ledger.placements,
            )
        val encoded = Json.encodeToJsonElement(ImpactFindingDocument.serializer(), document.refined()).jsonObject
        val expected = expected("finding").jsonObject
        assertEquals(
            expected.keys.associateWith { expected.getValue(it) },
            expected.keys.associateWith { encoded.getValue(it) },
        )
    }

    @Test
    fun `a site the Host could not place keeps the Host cause`() {
        val request = QueryImpactPlacements.requests(ledger.paths).single()
        val unplaced =
            ValueSitePlacementRead.Unplaced(ValueSitePlacementFailure.AUTHORITY_MOVED, RelationWorkCount.NONE)
        val document =
            path.impactDocument(
                ledger
                    .withPlacements(
                        QueryImpactPlacements.of(listOf(request to QueryImpactPlacementAnswer.Read(unplaced)))
                    )
                    .placements
            )
        assertEquals(
            expected("unplaced"),
            positions(document),
        )
    }

    @Test
    fun `a placement that the query grant withheld names the limit for each site`() {
        val request = QueryImpactPlacements.requests(ledger.paths).single()
        val document =
            path.impactDocument(
                ledger
                    .withPlacements(
                        QueryImpactPlacements.of(
                            listOf(
                                request to QueryImpactPlacementAnswer.Withheld(QueryHostReadLimit.WORK_LIMIT_REACHED)
                            )
                        )
                    )
                    .placements
            )
        assertEquals(expected("withheld"), positions(document))
    }

    @Test
    fun `a path the Host never placed says so for each site`() {
        val document = path.impactDocument(QueryImpactPlacements.NONE)
        assertEquals(
            expected("not_placed"),
            positions(document),
        )
    }

    /** The independent expected positions of one case, written out by hand. */
    private fun expected(case: String) =
        Json.parseToJsonElement(checkNotNull(javaClass.getResource("/query/impact-positions.expected.json")).readText())
            .jsonObject
            .getValue(case)

    private fun positions(document: ImpactProjected<ImpactPathDocument>) =
        Json.encodeToJsonElement(ImpactPathDocument.serializer(), document.refined()).jsonObject.getValue("positions")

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

    private fun placement(
        range: ExactDeclarationTextRange,
        start: ValueSourcePosition,
        end: ValueSourcePosition,
    ) = ValueSitePlacement(start, end, ValueSourceExcerpt.of(document, range).refined())

    private fun <S, F> Refinement<S, F>.refined(): S =
        when (this) {
            is Refinement.Refined -> value
            is Refinement.Rejected -> error(failure.toString())
        }
}
