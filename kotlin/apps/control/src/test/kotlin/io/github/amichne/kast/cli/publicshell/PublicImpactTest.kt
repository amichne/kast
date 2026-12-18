package io.github.amichne.kast.cli.publicshell

import io.github.amichne.kast.cli.rpc.ImpactReplyFixtures
import io.github.amichne.kast.cli.rpc.ToolRpcReply
import io.github.amichne.kast.cli.rpc.recipeResult
import io.github.amichne.kast.kernel.Refinement
import io.github.amichne.kast.protocol.contract.ImpactFindingExecutionStopDocument
import io.github.amichne.kast.protocol.contract.ImpactFindingTerminalDocument
import io.github.amichne.kast.protocol.contract.ImpactFlowUnsupportedDocument
import io.github.amichne.kast.protocol.contract.ImpactSitePlacementDocument
import io.github.amichne.kast.protocol.contract.ImpactSitePlacementFailureDocument
import io.github.amichne.kast.protocol.contract.QueryDeclaredEffectSetsDocument
import io.github.amichne.kast.protocol.contract.QueryDiscoveryCountDocument
import io.github.amichne.kast.protocol.contract.QueryImpactFlowDocument
import io.github.amichne.kast.protocol.contract.QueryOccurrenceProducerDocument
import io.github.amichne.kast.protocol.contract.QueryProducerSeedUnavailableDocument
import io.github.amichne.kast.protocol.registry.PublicToolCatalog
import io.github.amichne.kast.protocol.wire.presentation.AgentInterfaceDiscoveryFixture
import io.github.amichne.kast.protocol.wire.presentation.liveDocument
import kotlinx.serialization.json.Json
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test

class PublicImpactTest {
    private val scope =
        CliSourceDomain(
            sourceSets = null,
            directory = "src/main",
            sourcePolicy = CliSourcePolicy.PRODUCTION_ONLY,
            generatedSources = CliGeneratedSources.INCLUDE,
        )

    private fun request(seed: Int = 1, flow: QueryImpactFlowDocument = QueryImpactFlowDocument.KOTLIN_FORWARD_V1) =
        ImpactRequest(
            "exact:v5:A",
            (ImpactSeedIndex.parse(seed.toString()) as Refinement.Refined).value,
            flow,
            scope,
            QueryDeclaredEffectSetsDocument.All,
        )

    private fun collect(request: ImpactRequest, vararg calls: Pair<CliAction, ToolRpcReply>): ImpactOutcome {
        val tool = ScriptedSites(*calls)
        val outcome = ImpactCollector(tool).collect(request)
        tool.assertConsumed()
        return outcome
    }

    private val unseededCallers =
        ImpactReplyFixtures.callers(
            ImpactReplyFixtures.unseeded(QueryProducerSeedUnavailableDocument.JAVA_CALL_SITE),
            ImpactReplyFixtures.seeded(10),
            ImpactReplyFixtures.caller(QueryOccurrenceProducerDocument.None),
            ImpactReplyFixtures.unseeded(QueryProducerSeedUnavailableDocument.CONVENTION_CALL),
            ImpactReplyFixtures.unseeded(QueryProducerSeedUnavailableDocument.JAVA_CALL_SITE),
        )

    private val stopped =
        ImpactFindingTerminalDocument.ExecutionStop(ImpactFindingExecutionStopDocument.Cycle(count(1)))

    private fun flow(cause: ImpactFlowUnsupportedDocument) = ImpactFindingTerminalDocument.UnresolvedFlow(cause)

    @Test
    fun `the selected seed starts the run and the scope and sets reach only the callers query`() {
        val selected = request(seed = 2, flow = QueryImpactFlowDocument.KOTLIN_JAVA_FORWARD_V2)
        val callers =
            ImpactReplyFixtures.callers(
                ImpactReplyFixtures.unseeded(QueryProducerSeedUnavailableDocument.JAVA_CALL_SITE),
                ImpactReplyFixtures.seeded(10),
                ImpactReplyFixtures.seeded(40),
            )
        val run =
            CliAction.Run(
                source =
                    CliSource.Impact(
                        listOf(ImpactReplyFixtures.seed(40)),
                        flow = QueryImpactFlowDocument.KOTLIN_JAVA_FORWARD_V2,
                    ),
                steps = null,
                terminalStep = CliTerminal.Emit(CliOutput.ValuePaths),
                retention = CliRetention.RETAIN,
                executionBudget = CliBudget(maxReturnedBytes = SITES_PAGE_BYTES),
            )
        val outcome = collect(selected, callersAction(selected) to callers, run to ImpactReplyFixtures.traced)

        assertEquals(PublicShellExit.COMPLETE, presentImpact(outcome).exit)
        assertEquals(compact(resource("impact/traced.expected.json")), presentImpact(outcome).text)
        assertEquals(
            CliAction.Run(
                source = CliSource.References(listOf("exact:v5:A")),
                steps = listOf(CliExpandRelation(CliRelation.CALLERS, scope)),
                terminalStep = CliTerminal.Emit(CliOutput.Occurrences),
                retention = CliRetention.RETAIN,
                executionBudget = sitesBudget,
                declaredEffects = QueryDeclaredEffectSetsDocument.All,
            ),
            callersAction(selected),
        )
    }

    @Test
    fun `a proven run prints each value path as its sites, edges and stop`() {
        val selected = request()
        val outcome =
            collect(
                selected,
                callersAction(selected) to ImpactReplyFixtures.callers(ImpactReplyFixtures.seeded(10)),
                runAction(selected, ImpactReplyFixtures.seed(10)) to
                    ImpactReplyFixtures.traced(ImpactReplyFixtures.externalPath, ImpactReplyFixtures.stoppedPath),
            )

        assertEquals(PublicShellExit.COMPLETE, presentImpact(outcome).exit)
        assertEquals(compact(resource("impact/traced-paths.expected.json")), presentImpact(outcome).text)
    }

    @Test
    fun `a report states the live basis once and prints a site on another basis with its own`() {
        val selected = request()
        val outcome =
            collect(
                selected,
                callersAction(selected) to ImpactReplyFixtures.callers(ImpactReplyFixtures.seeded(10)),
                runAction(selected, ImpactReplyFixtures.seed(10)) to
                    ImpactReplyFixtures.qualified(ImpactReplyFixtures.peerPath),
                findingsAction(recipeResult.value) to
                    ImpactReplyFixtures.findings(flow(ImpactFlowUnsupportedDocument.EXTERNAL_CALL)),
            )

        assertEquals(PublicShellExit.SEMANTIC, presentImpact(outcome).exit)
        assertEquals(compact(resource("impact/partial-peer.expected.json")), presentImpact(outcome).text)
    }

    @Test
    fun `a path without the position of the expression where it stops is refused as unreadable`() {
        val selected = request()
        val outcome =
            collect(
                selected,
                callersAction(selected) to ImpactReplyFixtures.callers(ImpactReplyFixtures.seeded(10)),
                runAction(selected, ImpactReplyFixtures.seed(10)) to
                    ImpactReplyFixtures.traced(ImpactReplyFixtures.unplacedStopPath),
            )

        assertEquals(ImpactOutcome.Stopped(SitesStop.Refused(SitesRefusalReason.PAGE_UNREADABLE)), outcome)
    }

    @Test
    fun `a report prints a bounded number of paths and counts the rest`() {
        val selected = request()
        val many = Array(IMPACT_PATHS_SHOWN + 3) { ImpactReplyFixtures.stoppedPath }
        val outcome =
            collect(
                selected,
                callersAction(selected) to ImpactReplyFixtures.callers(ImpactReplyFixtures.seeded(10)),
                runAction(selected, ImpactReplyFixtures.seed(10)) to ImpactReplyFixtures.traced(*many),
            )

        val report = (outcome as ImpactOutcome.Traced).report
        assertEquals(IMPACT_PATHS_SHOWN + 3, report.paths)
        assertEquals(IMPACT_PATHS_SHOWN, report.valuePaths.size)
        assertEquals(3, report.valuePathsLeft)
    }

    @Test
    fun `a qualified run counts where its retained paths stop and keeps the semantic status`() {
        val selected = request()
        val outcome =
            collect(
                selected,
                callersAction(selected) to ImpactReplyFixtures.callers(ImpactReplyFixtures.seeded(10)),
                runAction(selected, ImpactReplyFixtures.seed(10)) to
                    ImpactReplyFixtures.qualified(ImpactReplyFixtures.externalPath),
                findingsAction(recipeResult.value) to
                    ImpactReplyFixtures.findings(
                        flow(ImpactFlowUnsupportedDocument.UNSUPPORTED_PROPERTY),
                        flow(ImpactFlowUnsupportedDocument.EXTERNAL_CALL),
                        stopped,
                        flow(ImpactFlowUnsupportedDocument.EXTERNAL_CALL),
                    ),
            )

        assertEquals(PublicShellExit.SEMANTIC, presentImpact(outcome).exit)
        assertEquals(compact(resource("impact/partial.expected.json")), presentImpact(outcome).text)
    }

    @Test
    fun `an unproven completion is summarized from its retained paths and keeps its own status`() {
        val selected = request()
        val outcome =
            collect(
                selected,
                callersAction(selected) to ImpactReplyFixtures.callers(ImpactReplyFixtures.seeded(10)),
                runAction(selected, ImpactReplyFixtures.seed(10)) to ImpactReplyFixtures.unproven,
                pathsAction(recipeResult.value) to ImpactReplyFixtures.qualified(ImpactReplyFixtures.stoppedPath),
                findingsAction(recipeResult.value) to ImpactReplyFixtures.findings(stopped),
            )

        val presented = presentImpact(outcome)
        assertEquals(preparePublicReply(ImpactReplyFixtures.unproven).exit, presented.exit)
        assertEquals(compact(resource("impact/unproven.expected.json")), presented.text)
        assertEquals(
            ImpactOutcome.Qualified(
                ImpactQualifiedReport(
                    completeness =
                        ImpactPartialCompleteness(
                            gaps = listOf(CompletenessGap.NOT_EXHAUSTIVE, CompletenessGap.COMPLETION_UNPROVEN)
                        ),
                    result = recipeResult.value,
                    live = AgentInterfaceDiscoveryFixture.basis().liveDocument(),
                    frontiers = listOf(ImpactFrontierCount("EXECUTION_STOP", 1)),
                    seedListing = ImpactSeedListing.Complete,
                    valuePaths =
                        listOf(
                            ImpactPathReport(
                                from =
                                    ImpactSitePosition(
                                        "/workspace/File.kt",
                                        10,
                                        25,
                                        ImpactSitePlacementDocument.Unplaced(
                                            ImpactSitePlacementFailureDocument.AUTHORITY_MOVED
                                        ),
                                    ),
                                steps = emptyList(),
                                stop = ImpactPathStop("EXECUTION_STOP"),
                            )
                        ),
                    valuePathsLeft = 0,
                ),
                presented.exit,
            ),
            outcome,
        )
    }

    @Test
    fun `a selection past the seeded rows is refused with the reason each other call has no seed`() {
        val selected = request(seed = 2)
        val outcome = collect(selected, callersAction(selected) to unseededCallers)

        assertEquals(PublicShellExit.INPUT, presentImpact(outcome).exit)
        assertEquals(compact(resource("impact/unseeded.expected.json")), presentImpact(outcome).text)
    }

    @Test
    fun `callers without a seed or a reason name no cause and no seeded row`() {
        val selected = request()
        val outcome =
            collect(
                selected,
                callersAction(selected) to
                    ImpactReplyFixtures.callers(ImpactReplyFixtures.caller(QueryOccurrenceProducerDocument.None)),
            )

        assertEquals(
            ImpactOutcome.Unseeded(
                ImpactSeedRefusal(causes = emptyList(), seeds = 0, seedListing = ImpactSeedListing.Complete)
            ),
            outcome,
        )
        assertEquals(
            "No callers row invokes it as a call that produces a value.",
            (outcome as ImpactOutcome.Unseeded).refusal.recovery,
        )
    }

    private fun parse(vararg flags: String) =
        parsePublicCliArguments(listOf("query", "impact", "--ref", "exact:v5:A", *flags))

    @Test
    fun `the command reads its seed, flow, scope and sets, and defaults to the first seed and flow`() {
        assertEquals(
            Refinement.Refined(
                PublicCliCommand.Impact(
                    PublicToolCatalog.COMPLETE,
                    PublicCliWorkspace.Current,
                    ImpactRequest(
                        "exact:v5:A",
                        ImpactSeedIndex.FIRST,
                        QueryImpactFlowDocument.KOTLIN_FORWARD_V1,
                        null,
                        null,
                    ),
                )
            ),
            parse(),
        )
        assertEquals(
            Refinement.Refined(
                PublicCliCommand.Impact(
                    PublicToolCatalog.COMPLETE,
                    PublicCliWorkspace.Current,
                    ImpactRequest(
                        "exact:v5:A",
                        (ImpactSeedIndex.parse("12") as Refinement.Refined).value,
                        QueryImpactFlowDocument.KOTLIN_JAVA_FORWARD_V2,
                        scope,
                        QueryDeclaredEffectSetsDocument.All,
                    ),
                )
            ),
            parse(
                "--seed",
                "12",
                "--flow",
                "kotlin-java-forward-v2",
                "--relation-in",
                "src/main",
                "--relation-production-only",
                "--declared-effects",
            ),
        )
    }

    @Test
    fun `the command rejects any other seed, flow or set spelling and a missing reference`() {
        for (flags in
            listOf(
                listOf("--seed", "0"),
                listOf("--seed", "01"),
                listOf("--seed", "-1"),
                listOf("--seed", ""),
                listOf("--flow", "KOTLIN_FORWARD_V1"),
                listOf("--declared-effects=a,,b"),
            )) assertEquals(
            Refinement.Rejected(PublicCliArgumentFailure.INVALID_VALUE),
            parse(*flags.toTypedArray()),
            "$flags",
        )
        assertEquals(
            Refinement.Rejected(PublicCliArgumentFailure.MISSING_VALUE),
            parsePublicCliArguments(listOf("query", "impact")),
        )
    }

    private fun count(value: Long) = (QueryDiscoveryCountDocument.parse(value) as Refinement.Refined).value

    private fun compact(text: String) = Json.encodeToString(Json.parseToJsonElement(text))

    private fun resource(name: String) = checkNotNull(javaClass.getResource("/$name")).readText()
}
