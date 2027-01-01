package io.github.amichne.kast.cli.publicshell

import io.github.amichne.kast.cli.rpc.AffectedReplyFixtures
import io.github.amichne.kast.cli.rpc.SitesReplyFixtures
import io.github.amichne.kast.cli.rpc.ToolRpcReply
import io.github.amichne.kast.cli.rpc.recipeResult
import io.github.amichne.kast.kernel.Refinement
import io.github.amichne.kast.protocol.contract.CompletenessGap
import io.github.amichne.kast.protocol.contract.QueryExecutionRejectionDocument
import io.github.amichne.kast.protocol.contract.SymbolKindDocument
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class PublicAffectedTest {
    private val file = "src/main/a.kt"
    private val changed = "fun a() {\n    call() // changed\n}\nfun b() = 1\n"
    private val aEnd = changed.indexOf("}\n") + 1
    private val bStart = changed.indexOf("fun b")
    private val texts = mapOf(file to changed, "src/main/Use.kt" to "a()\n", "src/test/UseTest.kt" to "\na()\n")
    private val lineTwo =
        "diff --git a/$file b/$file\n--- a/$file\n+++ b/$file\n@@ -2 +2 @@\n-    call()\n+    call() // changed\n"

    private val rowA = AffectedReplyFixtures.declaration("exact:v5:A", SymbolKindDocument.FUNCTION, "a", file, 0, aEnd)
    private val rowB =
        AffectedReplyFixtures.declaration("exact:v5:B", SymbolKindDocument.FUNCTION, "b", file, bStart, bStart + 11)

    private fun uses(reference: String) =
        firstAction(SitesRequest(reference, null, SitesCallableReferences.LISTED, SitesAccounting.OMITTED))

    private val usesOfA =
        uses("exact:v5:A") to
            SitesReplyFixtures.page(
                SitesReplyFixtures.reference("src/main/Use.kt", 0),
                SitesReplyFixtures.reference("src/test/UseTest.kt", 1),
            )

    private val setOfA = changedSetAction(listOf("exact:v5:A")) to AffectedReplyFixtures.changedSet(rowA)

    private fun collect(
        diff: String,
        vararg calls: Pair<CliAction, ToolRpcReply>,
        untracked: String = "",
        sources: Map<String, String> = texts,
        request: AffectedRequest = AffectedRequest("main", null),
    ): AffectedReport {
        val git = git(diff, untracked)
        val tool = ScriptedSites(*calls)
        val collected =
            AffectedCollector(git, tool, files(sources), ScriptedDiagnostics(), AffectedReaders.ONE).collect(request)
        git.assertConsumed()
        tool.assertConsumed()
        return when (collected) {
            is Refinement.Refined -> collected.value
            is Refinement.Rejected -> throw AssertionError("refused: ${collected.failure}")
        }
    }

    @Test
    fun `a changed line lists the production and test uses of its declaration outside the diff`() {
        val listed = listingAction(file) to AffectedReplyFixtures.listed(file, rowA, rowB)
        val report = collect(lineTwo, listed, usesOfA, setOfA)

        // Exact compact text: the recipe shell's text form reads these fields.
        assertEquals(
            compact(resource("affected/one-change.expected.json").replace("RESULT", recipeResult.value)),
            presentAffected(Refinement.Refined(report)).text,
        )
    }

    @Test
    fun `a listing whose completion is unproven maps with its retained rows and stays qualified`() {
        val report =
            collect(
                lineTwo,
                listingAction(file) to AffectedReplyFixtures.unproven,
                retainedAction(recipeResult.value) to AffectedReplyFixtures.qualified(file, rowA),
                usesOfA,
            )

        // The listing lacks `b`, so the census of the removed line is not proven either.
        assertEquals(
            listOf("DECLARATIONS_PARTIAL:$file", "REMOVED_CENSUS_UNVERIFIED:$file"),
            report.completeness.reasons,
        )
        assertEquals(listOf("a" to false), report.changed.map { it.name to it.completeness.proven() })
        assertFalse(report.completeness.proven())
    }

    @Test
    fun `a qualified listing maps with its proven rows and stays qualified`() {
        val report = collect(lineTwo, listingAction(file) to AffectedReplyFixtures.qualified(file, rowA), usesOfA)

        // The listing lacks `b`, so the census of the removed line is not proven either.
        assertEquals(
            listOf("DECLARATIONS_PARTIAL:$file", "REMOVED_CENSUS_UNVERIFIED:$file"),
            report.completeness.reasons,
        )
        assertEquals(listOf("src/main/Use.kt:1"), report.changed.single().production)
        // The row names its cause, and the file's own reason names it once in incomplete.
        assertEquals("DECLARATIONS_PARTIAL", report.changed.single().completeness.reasons.single())
    }

    @Test
    fun `a rejected listing keeps the type and reason Kast gave and counts its lines unmapped`() {
        val rejected =
            AffectedReplyFixtures.executionRejected(QueryExecutionRejectionDocument.DISCOVERY_SOURCE_SET_NOT_IN_MODEL)
        val report = collect(lineTwo, listingAction(file) to rejected)

        // Without a listing, the census of the file's removed lines is not proven either.
        assertEquals(
            listOf(
                "DECLARATIONS_REJECTED:EXECUTION_REJECTED/DISCOVERY_SOURCE_SET_NOT_IN_MODEL:$file",
                "REMOVED_CENSUS_UNVERIFIED:$file",
            ),
            report.completeness.reasons,
        )
        assertEquals(1 to emptyList<AffectedEntry>(), report.unmappedLines to report.changed)
        assertEquals(listOf("$file:2-2"), report.unmappedRanges)
    }

    @Test
    fun `only a Kotlin script outside every source root is listed apart and leaves the answer complete`() {
        val outside =
            AffectedReplyFixtures.executionRejected(
                QueryExecutionRejectionDocument.DISCOVERY_DIRECTORY_OUTSIDE_SOURCE_ROOTS
            )
        val script = "build.gradle.kts"
        val scriptDiff =
            "diff --git a/$script b/$script\n--- a/$script\n+++ b/$script\n@@ -1,0 +2 @@\n+version = \"2\"\n"

        val listed = collect(scriptDiff, listingAction(script) to outside)
        val source = collect(lineTwo, listingAction(file) to outside)

        assertEquals(
            Triple(true, listOf(script), 0),
            Triple(listed.completeness.proven(), listed.scriptsOutsideSourceRoots, listed.unmappedLines),
        )
        assertEquals(
            listOf(
                "DECLARATIONS_REJECTED:EXECUTION_REJECTED/DISCOVERY_DIRECTORY_OUTSIDE_SOURCE_ROOTS:$file",
                "REMOVED_CENSUS_UNVERIFIED:$file",
            ),
            source.completeness.reasons,
        )
        assertEquals(emptyList<String>(), source.scriptsOutsideSourceRoots)
    }

    @Test
    fun `untracked sources leave the answer incomplete and are listed`() {
        val report =
            collect(
                lineTwo,
                listingAction(file) to AffectedReplyFixtures.listed(file, rowA, rowB),
                usesOfA,
                untracked = "src/main/New.kt\u0000",
            )

        assertEquals(listOf("UNTRACKED_SOURCES"), report.completeness.reasons)
        assertEquals(listOf("src/main/New.kt"), report.untrackedSources)
        assertFalse(report.completeness.proven())
    }

    @Test
    fun `an incomplete report exits with the semantic status and a complete report exits complete`() {
        val listed = listingAction(file) to AffectedReplyFixtures.listed(file, rowA, rowB)
        val complete = collect(lineTwo, listed, usesOfA, setOfA)
        val incomplete = collect(lineTwo, listed, usesOfA, untracked = "src/main/New.kt\u0000")

        // A caller that reads only the status must not take an unproven answer as a complete one.
        assertTrue(complete.completeness.proven())
        assertFalse(incomplete.completeness.proven())
        assertEquals(PublicShellExit.COMPLETE, presentAffected(Refinement.Refined(complete)).exit)
        assertEquals(PublicShellExit.SEMANTIC, presentAffected(Refinement.Refined(incomplete)).exit)
    }

    @Test
    fun `a use list that accepts a partial answer lists its confirmed uses as partial and exits 10`() {
        val accepting = AffectedRequest("main", null, CliAcceptedCompleteness.PARTIAL)
        val partialUses =
            firstAction(
                SitesRequest(
                    "exact:v5:A",
                    null,
                    SitesCallableReferences.LISTED,
                    SitesAccounting.OMITTED,
                    acceptedCompleteness = CliAcceptedCompleteness.PARTIAL,
                )
            ) to SitesReplyFixtures.partialAnswer(SitesReplyFixtures.reference("src/main/Use.kt", 0))
        val report =
            collect(
                lineTwo,
                listingAction(file) to AffectedReplyFixtures.listed(file, rowA, rowB),
                partialUses,
                setOfA,
                request = accepting,
            )

        val entry = report.changed.single()
        assertEquals(listOf("src/main/Use.kt:1"), entry.production)
        assertEquals(CompletenessState.PARTIAL, entry.completeness.state)
        assertEquals(CompletenessGap.PARTIAL_REPLY, entry.completeness.gaps.last())
        assertFalse(entry.completeness.proven() || report.completeness.proven())
        assertEquals(PublicShellExit.SEMANTIC, presentAffected(Refinement.Refined(report)).exit)
    }

    @Test
    fun `a use list that a reply stopped carries that reply and leaves the answer incomplete`() {
        val stopped =
            uses("exact:v5:A") to SitesReplyFixtures.qualified(SitesReplyFixtures.reference("src/main/Use.kt", 0))
        val listed = listingAction(file) to AffectedReplyFixtures.listed(file, rowA, rowB)
        val report = collect(lineTwo, listed, stopped, setOfA)

        val entry = report.changed.single()
        assertNull(entry.summary)
        assertEquals("PARTIAL", entry.rejection?.jsonObject?.get("type")?.toString()?.trim('"'))
        assertFalse(entry.completeness.proven() || report.completeness.proven())
        // The gap names the partial reply, so no reason restates it; the report's reason only locates the list.
        assertEquals(
            listOf(CompletenessGap.PARTIAL_REPLY) to emptyList<String>(),
            entry.completeness.gaps to entry.completeness.reasons,
        )
        assertEquals(listOf("USES_INCOMPLETE:a:$file"), report.completeness.reasons)
    }

    @Test
    fun `a rejected use list names its rejection, its cause and its omission reasons`() {
        val document = Json.parseToJsonElement(resource("affected/uses-unproven.document.json")).jsonObject
        val rejected = uses("exact:v5:A") to ToolRpcReply.RejectedDocument(document)
        val listed = listingAction(file) to AffectedReplyFixtures.listed(file, rowA, rowB)
        val report = collect(lineTwo, listed, rejected, setOfA)

        val cause = "COMPLETION_UNPROVEN/INCOMPLETE_EXECUTION/PROVIDER_INCOMPLETE"
        assertEquals(cause, report.changed.single().completeness.reasons.single())
        assertEquals(listOf("USES_INCOMPLETE:a:$file:$cause"), report.completeness.reasons)
    }

    @Test
    fun `unmapped lines are file ranges in diff order, at most a bounded number`() {
        val lines = listOf("a.kt" to 1, "a.kt" to 2, "a.kt" to 4, "b.kt" to 5, "b.kt" to 6)
        val many = (1..AFFECTED_UNMAPPED_RANGES + 1).map { "c.kt" to it * 2 }

        assertEquals(listOf("a.kt:1-2", "a.kt:4-4", "b.kt:5-6"), unmappedRanges(lines))
        assertEquals(AFFECTED_UNMAPPED_RANGES, unmappedRanges(many).size)
    }

    @Test
    fun `a refusal names its reason and exits with its status`() {
        val presented = presentAffected(Refinement.Rejected(AffectedRefusalReason.BASE_UNRESOLVED))

        assertEquals(compact(resource("affected/refusal.expected.json")), presented.text)
        assertEquals(PublicShellExit.INPUT, presented.exit)
    }

    @Test
    fun `a site inside the diff counts in uses_in_diff and a test source set path is a test`() {
        val usesInDiff =
            uses("exact:v5:A") to
                SitesReplyFixtures.page(
                    SitesReplyFixtures.reference(file, changed.indexOf("call")),
                    SitesReplyFixtures.reference("lib/src/testFixtures/F.kt", 0),
                    SitesReplyFixtures.reference("lib/src/integrationTest/I.kt", 0),
                )
        val sources = texts + mapOf("lib/src/testFixtures/F.kt" to "a()\n", "lib/src/integrationTest/I.kt" to "a()\n")
        val report =
            collect(
                lineTwo,
                listingAction(file) to AffectedReplyFixtures.listed(file, rowA, rowB),
                usesInDiff,
                setOfA,
                sources = sources,
            )

        val entry = report.changed.single()
        assertEquals(1, entry.usesInDiff)
        assertEquals(listOf("lib/src/integrationTest/I.kt:1", "lib/src/testFixtures/F.kt:1"), entry.tests)
        assertTrue(entry.production.isEmpty() && report.completeness.proven())
    }

    private fun compact(text: String) = Json.encodeToString(Json.parseToJsonElement(text))

    private fun resource(name: String) = checkNotNull(javaClass.getResource("/$name")).readText()
}

internal const val AFFECTED_COMMIT = "0123456789abcdef0123456789abcdef01234567"

/** git that resolves `main`, prints [diff] and lists [untracked], NUL-separated, in a repository without submodules. */
internal fun git(diff: String, untracked: String = ""): ScriptedGit =
    ScriptedGit(
        listOf("rev-parse", "--verify", "--quiet", "main^{commit}") to exited("$AFFECTED_COMMIT\n"),
        diffArguments(AFFECTED_COMMIT) to exited(diff),
        untrackedArguments to exited(untracked),
        stagedArguments to exited(""),
        changedEntryArguments(AFFECTED_COMMIT) to exited(""),
    )

/** The index entry of a submodule, as `git ls-files -z --stage` prints it. */
internal fun stagedSubmodule(path: String): String = "160000 $AFFECTED_COMMIT 0\t$path\u0000"

internal fun files(texts: Map<String, String>) = SitesFiles { texts[it]?.toByteArray() }
