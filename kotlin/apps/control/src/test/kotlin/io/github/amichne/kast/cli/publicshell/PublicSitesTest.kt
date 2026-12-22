package io.github.amichne.kast.cli.publicshell

import io.github.amichne.kast.cli.rpc.RecipeCallers
import io.github.amichne.kast.cli.rpc.RecipePageFixtures
import io.github.amichne.kast.cli.rpc.SitesReplyFixtures
import io.github.amichne.kast.cli.rpc.ToolRpcReply
import io.github.amichne.kast.cli.rpc.firstRows
import io.github.amichne.kast.cli.rpc.fixtureValue
import io.github.amichne.kast.cli.rpc.lastRows
import io.github.amichne.kast.cli.rpc.recipeResult
import io.github.amichne.kast.cli.rpc.retained
import io.github.amichne.kast.protocol.contract.CompletenessGap
import io.github.amichne.kast.protocol.contract.QueryResultCursor
import io.github.amichne.kast.protocol.contract.RelationReferenceContextDocument
import kotlinx.serialization.json.Json
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertInstanceOf
import org.junit.jupiter.api.Test

class PublicSitesTest {
    private val request = SitesRequest("exact:v5:T", domain = null)
    private val result = recipeResult.value

    private val a =
        listOf("import demo.Target", "  // see Target", "val a = Target()", "val f = ::Target").joinToString("\n")
    private val b = "class B : Target\n"
    private val files = mapOf("A.kt" to a, "B.kt" to b)

    private fun at(text: String, line: Int): Int =
        text.lines().take(line - 1).sumOf { it.length + 1 } + text.lines()[line - 1].indexOf("Target")

    @Test
    fun `one page lists code and type sites in source order and only counts the rest`() {
        val page =
            SitesReplyFixtures.page(
                SitesReplyFixtures.reference("B.kt", at(b, 1), RelationReferenceContextDocument.TYPE),
                SitesReplyFixtures.reference("A.kt", at(a, 4), RelationReferenceContextDocument.CALLABLE_REFERENCE),
                SitesReplyFixtures.reference("A.kt", at(a, 3)),
                SitesReplyFixtures.reference("A.kt", at(a, 3) + 1, RelationReferenceContextDocument.LABEL),
                SitesReplyFixtures.reference("A.kt", at(a, 2)),
                SitesReplyFixtures.reference("A.kt", at(a, 1), RelationReferenceContextDocument.IMPORT),
            )
        val tool = ScriptedSites(firstAction(request) to page)

        val outcome = SitesCollector(tool, files(files)).collect(request)

        tool.assertConsumed()
        assertReport("sites/one-page.expected.json", outcome)
    }

    @Test
    fun `omitted line text leaves each site's text out but still classifies by it, with the same query`() {
        val page =
            SitesReplyFixtures.page(
                SitesReplyFixtures.reference("B.kt", at(b, 1), RelationReferenceContextDocument.TYPE),
                SitesReplyFixtures.reference("A.kt", at(a, 4), RelationReferenceContextDocument.CALLABLE_REFERENCE),
                SitesReplyFixtures.reference("A.kt", at(a, 3)),
                SitesReplyFixtures.reference("A.kt", at(a, 3) + 1, RelationReferenceContextDocument.LABEL),
                SitesReplyFixtures.reference("A.kt", at(a, 2)),
                SitesReplyFixtures.reference("A.kt", at(a, 1), RelationReferenceContextDocument.IMPORT),
            )
        val omitted = request.copy(lineText = SitesLineText.OMITTED)
        // The line text is presentation only: the query is the one that lists it.
        val tool = ScriptedSites(firstAction(request) to page)

        val outcome = SitesCollector(tool, files(files)).collect(omitted)

        tool.assertConsumed()
        assertReport("sites/one-page-without-text.expected.json", outcome)
    }

    @Test
    fun `later pages join the first and accounted positions follow source order`() {
        val (first, last) =
            SitesReplyFixtures.pages(
                SitesReplyFixtures.reference("B.kt", at(b, 1), RelationReferenceContextDocument.TYPE),
                SitesReplyFixtures.reference("A.kt", at(a, 4), RelationReferenceContextDocument.CALLABLE_REFERENCE),
            )
        val listed =
            request.copy(
                callableReferences = SitesCallableReferences.LISTED,
                accounting = SitesAccounting.REPORTED,
            )
        val tool = ScriptedSites(firstAction(listed) to first, rowsAction(result, cursor(1)) to last)

        val outcome = SitesCollector(tool, files(files)).collect(listed)

        tool.assertConsumed()
        assertReport("sites/paged-accounted.expected.json", outcome)
    }

    @Test
    fun `Kast places a row the file cannot place and the file supplies its text`() {
        val beyond = b.length + 4
        val tool =
            ScriptedSites(
                firstAction(request) to SitesReplyFixtures.page(SitesReplyFixtures.reference("B.kt", beyond)),
                sourceAction("candidate:v5:$beyond") to SitesReplyFixtures.source(1),
            )

        val outcome = SitesCollector(tool, files(files)).collect(request)

        tool.assertConsumed()
        assertReport("sites/kast-placed.expected.json", outcome)
    }

    @Test
    fun `an accounted import in an unreadable file takes its line from Kast without a column`() {
        val accounted = request.copy(accounting = SitesAccounting.REPORTED)
        val row = SitesReplyFixtures.reference("Gone.kt", 3, RelationReferenceContextDocument.IMPORT)
        val tool =
            ScriptedSites(
                firstAction(accounted) to SitesReplyFixtures.page(row),
                sourceAction("candidate:v5:3") to SitesReplyFixtures.source(4),
            )

        val outcome = SitesCollector(tool, files(files)).collect(accounted)

        tool.assertConsumed()
        assertReport("sites/kast-placed-import.expected.json", outcome)
    }

    @Test
    fun `a listed site in an unreadable file is refused after Kast places it`() {
        val tool =
            ScriptedSites(
                firstAction(request) to SitesReplyFixtures.page(SitesReplyFixtures.reference("Gone.kt", 3)),
                sourceAction("candidate:v5:3") to SitesReplyFixtures.source(4),
            )

        val outcome = SitesCollector(tool, files(files)).collect(request)

        tool.assertConsumed()
        assertEquals(SitesStop.Refused(SitesRefusalReason.SOURCE_LINE_UNREADABLE), outcome)
    }

    @Test
    fun `a listed site without a candidate selector is refused before any source read`() {
        val row = SitesReplyFixtures.reference("A.kt", at(a, 3), candidate = "occurrence:v5:3")
        val tool = ScriptedSites(firstAction(request) to SitesReplyFixtures.page(row))

        val outcome = SitesCollector(tool, files(files)).collect(request)

        tool.assertConsumed()
        assertEquals(SitesStop.Refused(SitesRefusalReason.CANDIDATE_MISSING), outcome)
    }

    @Test
    fun `a counted row needs no line, so an unplaceable import asks Kast nothing`() {
        val row = SitesReplyFixtures.reference("Gone.kt", 3, RelationReferenceContextDocument.ALIASED_IMPORT)
        val tool = ScriptedSites(firstAction(request) to SitesReplyFixtures.page(row))

        val outcome =
            assertInstanceOf(SitesOutcome.Reported::class.java, SitesCollector(tool, files(files)).collect(request))

        tool.assertConsumed()
        assertEquals(1, outcome.report.importLines)
        assertEquals(emptyList<SitesSite>(), outcome.report.sites)
        assertEquals(null, outcome.report.accounted)
    }

    @Test
    fun `a first page that is not complete is printed unchanged with its exit status`() {
        val reply = SitesReplyFixtures.qualified(SitesReplyFixtures.reference("A.kt", at(a, 3)))
        val tool = ScriptedSites(firstAction(request) to reply)

        val outcome =
            assertInstanceOf(SitesStop.Passed::class.java, SitesCollector(tool, files(files)).collect(request))

        tool.assertConsumed()
        assertEquals(preparePublicReply(reply), outcome.output)
        assertEquals(PublicShellExit.SEMANTIC, outcome.output.exit)
    }

    @Test
    fun `a page row outside the occurrences contract is unreadable`() {
        val symbols = RecipePageFixtures.complete(retained(RecipeCallers.question, listOf(RecipeCallers.directRow)))
        val tool = ScriptedSites(firstAction(request) to symbols)

        val outcome = SitesCollector(tool, files(files)).collect(request)

        tool.assertConsumed()
        assertEquals(SitesStop.Refused(SitesRefusalReason.PAGE_UNREADABLE), outcome)
    }

    @Test
    fun `a first page with more evidence settles the completeness on the evidence after the last row`() {
        val rows =
            listOf(
                SitesReplyFixtures.reference("A.kt", at(a, 3)),
                SitesReplyFixtures.reference("B.kt", at(b, 1), RelationReferenceContextDocument.TYPE),
            )
        val retained = SitesReplyFixtures.withEvidence(rows)
        val first = RecipePageFixtures.complete(retained.firstRows(1))
        val last = RecipePageFixtures.complete(retained.lastRows(1))
        val evidence = RecipePageFixtures.complete(retained.lastRows(2))
        val tool =
            ScriptedSites(
                firstAction(request) to first,
                rowsAction(result, cursor(1)) to last,
                evidenceAction(result, rows = 2, position = 0) to evidence,
            )

        val outcome =
            assertInstanceOf(SitesOutcome.Reported::class.java, SitesCollector(tool, files(files)).collect(request))

        tool.assertConsumed()
        assertFalse(CompletenessGap.EVIDENCE_INCOMPLETE in outcome.report.completeness.gaps)
        assertEquals(2, outcome.report.sites.size)
    }

    private fun assertReport(resource: String, outcome: SitesOutcome) {
        val reported = assertInstanceOf(SitesOutcome.Reported::class.java, outcome)
        val presented = presentSites(reported)
        assertEquals(PublicShellExit.COMPLETE, presented.exit)
        // Exact compact text: the recipe shell matches the completeness fields in this order.
        assertEquals(Json.encodeToString(Json.parseToJsonElement(resource(resource))), presented.text)
    }

    private fun resource(name: String) = checkNotNull(javaClass.getResource("/$name")).readText()

    private fun cursor(value: Int) = QueryResultCursor.parse(value).fixtureValue()

    private fun files(texts: Map<String, String>) = SitesFiles { texts[it]?.toByteArray() }
}

/** Replays exactly these calls in order; an unexpected, excess or unconsumed call fails the case. */
internal class ScriptedSites(vararg expected: Pair<CliAction, ToolRpcReply>) : SitesTool {
    private val remaining = ArrayDeque(expected.toList())
    private val failures = mutableListOf<String>()

    override fun call(action: CliAction): SitesExchange {
        val next = remaining.removeFirstOrNull()
        if (next == null || next.first != action) {
            failures += "unexpected call $action, expected ${next?.first}"
            throw AssertionError(failures.last())
        }
        return SitesExchange(next.second, preparePublicReply(next.second))
    }

    fun assertConsumed() {
        assertEquals(emptyList<String>(), failures)
        assertEquals(emptyList<CliAction>(), remaining.map { it.first })
    }
}
