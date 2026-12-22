package io.github.amichne.kast.cli.publicshell

import io.github.amichne.kast.cli.rpc.ImpactReplyFixtures
import io.github.amichne.kast.cli.rpc.recipeResult
import io.github.amichne.kast.protocol.contract.CompletenessGap
import io.github.amichne.kast.protocol.contract.ImpactFindingTerminalDocument
import io.github.amichne.kast.protocol.contract.ImpactFlowUnsupportedDocument
import io.github.amichne.kast.protocol.contract.QueryImpactFlowDocument
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test

/** An impact run that accepts a partial answer reports its confirmed paths as partial and never as complete. */
class PublicImpactPartialAnswerTest {
    private val request =
        ImpactRequest(
            "exact:v5:A",
            ImpactSeedIndex.FIRST,
            QueryImpactFlowDocument.KOTLIN_FORWARD_V1,
            null,
            null,
            CliAcceptedCompleteness.PARTIAL,
        )

    @Test
    fun `a run that accepts a partial answer reports its confirmed paths and findings as partial and exits 10`() {
        val tool =
            ScriptedSites(
                callersAction(request) to ImpactReplyFixtures.partialCallers(ImpactReplyFixtures.seeded(10)),
                runAction(request, ImpactReplyFixtures.seed(10)) to
                    ImpactReplyFixtures.partialAnswer(ImpactReplyFixtures.externalPath),
                findingsAction(recipeResult.value) to
                    ImpactReplyFixtures.findings(
                        ImpactFindingTerminalDocument.UnresolvedFlow(ImpactFlowUnsupportedDocument.EXTERNAL_CALL)
                    ),
            )
        val outcome = ImpactCollector(tool).collect(request)
        tool.assertConsumed()

        val report = (outcome as ImpactOutcome.Qualified).report
        assertEquals(
            ReportCompleteness.of(listOf(CompletenessGap.NOT_EXHAUSTIVE, CompletenessGap.PARTIAL_REPLY)),
            report.completeness,
        )
        assertEquals(1, report.valuePaths.size)
        assertEquals(listOf(ImpactFrontierCount("UNRESOLVED_FLOW:EXTERNAL_CALL", 1)), report.frontiers)
        assertEquals(PublicShellExit.SEMANTIC, presentImpact(outcome).exit)
    }
}
