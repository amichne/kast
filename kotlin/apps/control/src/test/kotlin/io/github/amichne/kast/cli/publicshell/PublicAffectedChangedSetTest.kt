package io.github.amichne.kast.cli.publicshell

import io.github.amichne.kast.cli.rpc.AffectedReplyFixtures
import io.github.amichne.kast.cli.rpc.SitesReplyFixtures
import io.github.amichne.kast.cli.rpc.ToolRpcReply
import io.github.amichne.kast.cli.rpc.recipeResult
import io.github.amichne.kast.kernel.Refinement
import io.github.amichne.kast.protocol.contract.QueryExecutionRejectionDocument
import io.github.amichne.kast.protocol.contract.QueryResultItemDocument
import io.github.amichne.kast.protocol.contract.SymbolKindDocument
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertInstanceOf
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

/** The changed declarations as one retained result, which a later query can take as a complete set. */
class PublicAffectedChangedSetTest {
    private val main = "src/main/a.kt"
    private val test = "src/test/ATest.kt"
    private val mainText = "fun a() = b()\nfun b() = 2\n"
    private val testText = "fun checksB() = b()\n"
    private val diff = added(main, mainText) + added(test, testText)
    private val a = declaration(id = "A", name = "a", file = main, start = 0, end = 13)
    private val b = declaration(id = "B", name = "b", file = main, start = 14, end = 25)
    private val checksB = declaration(id = "T", name = "checksB", file = test, start = 0, end = 19)
    private val changedReferences = listOf("exact:v5:A", "exact:v5:B", "exact:v5:T")
    private val listedMain = listingAction(main) to AffectedReplyFixtures.listed(main, a, b)
    private val listedTest = listingAction(test) to AffectedReplyFixtures.listed(test, checksB)
    private val changedSet = changedSetAction(changedReferences)
    private val uses =
        arrayOf(
            uses("A"),
            uses(
                "B",
                SitesReplyFixtures.reference(main, mainText.indexOf("b()")),
                SitesReplyFixtures.reference(test, testText.indexOf("b()")),
            ),
            uses("T"),
        )

    private fun declaration(id: String, name: String, file: String, start: Int, end: Int) =
        AffectedReplyFixtures.declaration(
            ref = "exact:v5:$id",
            kind = SymbolKindDocument.FUNCTION,
            name = name,
            file = file,
            start = start,
            end = end,
        )

    private fun uses(id: String, vararg sites: QueryResultItemDocument): Pair<CliAction, ToolRpcReply> =
        firstAction(
            SitesRequest(
                reference = "exact:v5:$id",
                domain = null,
                callableReferences = SitesCallableReferences.LISTED,
                accounting = SitesAccounting.OMITTED,
            )
        ) to SitesReplyFixtures.page(*sites)

    private fun added(file: String, text: String): String {
        val lines = text.trimEnd().lines()
        return "diff --git a/$file b/$file\n--- a/$file\n+++ b/$file\n@@ -0,0 +1,${lines.size} @@\n" +
            lines.joinToString("") { "+$it\n" }
    }

    private fun collect(vararg calls: Pair<CliAction, ToolRpcReply>, untracked: String = ""): AffectedReport {
        val tool = ScriptedSites(*calls)
        val collected =
            AffectedCollector(
                    git = git(diff, untracked),
                    tool = tool,
                    files = files(mapOf(main to mainText, test to testText)),
                    diagnostics = ScriptedDiagnostics(),
                    readers = AffectedReaders.ONE,
                )
                .collect(AffectedRequest("main", null))
        tool.assertConsumed()
        return when (collected) {
            is Refinement.Refined -> collected.value
            is Refinement.Rejected -> throw AssertionError("refused: ${collected.failure}")
        }
    }

    @Test
    fun `every changed declaration has its reference and is in one retained result`() {
        val reply = AffectedReplyFixtures.changedSet(a, b, checksB)
        val report = collect(listedMain, listedTest, *uses, changedSet to reply)

        assertEquals(changedReferences, report.changed.map(AffectedEntry::ref))
        assertEquals(AffectedChangedSet.Retained(recipeResult.value), report.changedSet)
    }

    @Test
    fun `the uses inside the diff are counted apart for production and test files`() {
        val reply = AffectedReplyFixtures.changedSet(a, b, checksB)
        val entry = collect(listedMain, listedTest, *uses, changedSet to reply).changed[1]

        assertEquals("b", entry.name)
        assertEquals(Triple(2, 1, 1), Triple(entry.usesInDiff, entry.productionInDiff, entry.testsInDiff))
    }

    @Test
    fun `a listing that can lack a declaration retains no set`() {
        // The scripted calls hold no set read, so a read fails the case.
        val report = collect(listingAction(main) to AffectedReplyFixtures.qualified(main, a, b), listedTest, *uses)

        assertEquals(AffectedChangedSet.Unproven, report.changedSet)
        assertEquals(listOf("DECLARATIONS_PARTIAL:$main"), report.completeness.reasons)
    }

    @Test
    fun `an untracked source declares what no diff holds and retains no set`() {
        val report = collect(listedMain, listedTest, *uses, untracked = "src/main/New.kt\u0000")

        assertEquals(AffectedChangedSet.Unproven, report.changedSet)
    }

    @Test
    fun `an unproven use list leaves the declarations proven and retains the set`() {
        val stopped = uses.first().first to SitesReplyFixtures.qualified(SitesReplyFixtures.reference(main, 0))
        val reply = AffectedReplyFixtures.changedSet(a, b, checksB)
        val report = collect(listedMain, listedTest, stopped, uses[1], uses[2], changedSet to reply)

        assertEquals(false, report.completeness.proven())
        assertEquals(AffectedChangedSet.Retained(recipeResult.value), report.changedSet)
    }

    @Test
    fun `a rejected set keeps the reply of Kast and leaves the report complete`() {
        val reply =
            AffectedReplyFixtures.executionRejected(QueryExecutionRejectionDocument.DISCOVERY_SOURCE_SET_NOT_IN_MODEL)
        val report = collect(listedMain, listedTest, *uses, changedSet to reply)

        val rejected = assertInstanceOf(AffectedChangedSet.Rejected::class.java, report.changedSet)
        val document = rejected.rejection.jsonObject
        assertEquals("REJECTED_DOCUMENT", document.getValue("type").jsonPrimitive.content)
        assertTrue("DISCOVERY_SOURCE_SET_NOT_IN_MODEL" in document.getValue("document").toString(), "$document")
        assertEquals(true, report.completeness.proven())
    }

    @Test
    fun `more declarations than one query takes are not cut to a smaller set`() {
        fun retain(count: Int, vararg calls: Pair<CliAction, ToolRpcReply>): AffectedChangedSet {
            val tool = ScriptedSites(*calls)
            val references = (1..count).map { "exact:v5:$it" }
            return retainChangedSet(RetainedPager(tool), AffectedChangedReferences.Proven(references)).also {
                tool.assertConsumed()
            }
        }
        val limit = AFFECTED_SET_REFERENCES
        val full = changedSetAction((1..limit).map { "exact:v5:$it" }) to AffectedReplyFixtures.changedSet(a)

        assertEquals(AffectedChangedSet.Retained(recipeResult.value), retain(limit, full))
        assertEquals(AffectedChangedSet.OverLimit(limit), retain(limit + 1))
        assertEquals(AffectedChangedSet.Empty, retain(0))
    }
}
