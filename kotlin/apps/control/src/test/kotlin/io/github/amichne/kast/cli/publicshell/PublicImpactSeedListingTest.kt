package io.github.amichne.kast.cli.publicshell

import io.github.amichne.kast.cli.rpc.AffectedReplyFixtures
import io.github.amichne.kast.cli.rpc.ImpactReplyFixtures
import io.github.amichne.kast.cli.rpc.ToolRpcReply
import io.github.amichne.kast.cli.rpc.recipeResult
import io.github.amichne.kast.kernel.Refinement
import io.github.amichne.kast.protocol.contract.CompletenessGap
import io.github.amichne.kast.protocol.contract.QueryCompletionUnprovenReason
import io.github.amichne.kast.protocol.contract.QueryDeclaredEffectSetsDocument
import io.github.amichne.kast.protocol.contract.QueryExecutionRejectionDocument
import io.github.amichne.kast.protocol.contract.QueryImpactFlowDocument
import io.github.amichne.kast.protocol.contract.QueryProducerSeedUnavailableDocument
import kotlinx.serialization.json.Json
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test

/** A seed is a call expression: a callers listing that Kast did not prove complete still supplies its proven seeds. */
class PublicImpactSeedListingTest {
    private fun request(seed: Int = 1) =
        ImpactRequest(
            "exact:v5:A",
            (ImpactSeedIndex.parse(seed.toString()) as Refinement.Refined).value,
            QueryImpactFlowDocument.KOTLIN_FORWARD_V1,
            null,
            QueryDeclaredEffectSetsDocument.All,
        )

    private fun collect(request: ImpactRequest, vararg calls: Pair<CliAction, ToolRpcReply>): ImpactOutcome {
        val tool = ScriptedSites(*calls)
        val outcome = ImpactCollector(tool).collect(request)
        tool.assertConsumed()
        return outcome
    }

    @Test
    fun `a rejected callers listing seeds from the rows it retained and names what it leaves unproven`() {
        val selected = request()
        val outcome =
            collect(
                selected,
                callersAction(selected) to ImpactReplyFixtures.unprovenCallers,
                retainedCallersAction(recipeResult.value) to
                    ImpactReplyFixtures.callers(ImpactReplyFixtures.seeded(10)),
                runAction(selected, ImpactReplyFixtures.seed(10)) to ImpactReplyFixtures.traced,
            )

        // The run from a seed is proven, so its status stays complete; the listing qualifies only the seed choice.
        assertEquals(PublicShellExit.COMPLETE, presentImpact(outcome).exit)
        assertEquals(compact(resource("impact/traced-unproven-listing.expected.json")), presentImpact(outcome).text)
    }

    @Test
    fun `a qualified callers listing seeds from its proven rows and names its gap`() {
        val selected = request()
        val outcome =
            collect(
                selected,
                callersAction(selected) to
                    ImpactReplyFixtures.qualifiedCallers(
                        ImpactReplyFixtures.unseeded(QueryProducerSeedUnavailableDocument.JAVA_CALL_SITE),
                        ImpactReplyFixtures.seeded(10),
                    ),
                runAction(selected, ImpactReplyFixtures.seed(10)) to ImpactReplyFixtures.traced,
            )

        assertEquals(PublicShellExit.COMPLETE, presentImpact(outcome).exit)
        assertEquals(compact(resource("impact/traced-partial-listing.expected.json")), presentImpact(outcome).text)
    }

    @Test
    fun `a refusal from a rejected callers listing counts only the proven seeds and names the gap`() {
        val selected = request(seed = 2)
        val outcome =
            collect(
                selected,
                callersAction(selected) to ImpactReplyFixtures.unprovenCallers,
                retainedCallersAction(recipeResult.value) to
                    ImpactReplyFixtures.callers(ImpactReplyFixtures.seeded(10)),
            )

        assertEquals(
            ImpactOutcome.Unseeded(
                ImpactSeedRefusal(
                    causes = emptyList(),
                    seeds = 1,
                    seedListing =
                        ImpactSeedListing.of(
                            ReportCompleteness.of(
                                CallersGap.Unproven(QueryCompletionUnprovenReason.CALLBACK_GRAPH_UNPROVEN),
                                listOf(CompletenessGap.NOT_EXHAUSTIVE),
                            )
                        ),
                )
            ),
            outcome,
        )
        assertEquals(PublicShellExit.INPUT, presentImpact(outcome).exit)
    }

    @Test
    fun `a callers rejection that retains no rows is printed unchanged and starts no run`() {
        val selected = request()
        val callers =
            AffectedReplyFixtures.executionRejected(QueryExecutionRejectionDocument.DISCOVERY_SOURCE_SET_NOT_IN_MODEL)
        val outcome = collect(selected, callersAction(selected) to callers)

        assertEquals(preparePublicReply(callers), presentImpact(outcome))
    }

    private fun compact(text: String) = Json.encodeToString(Json.parseToJsonElement(text))

    private fun resource(name: String) = checkNotNull(javaClass.getResource("/$name")).readText()
}
