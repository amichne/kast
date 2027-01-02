package io.github.amichne.kast.cli.publicshell

import io.github.amichne.kast.cli.rpc.AffectedReplyFixtures
import io.github.amichne.kast.cli.rpc.SitesReplyFixtures
import io.github.amichne.kast.kernel.Refinement
import io.github.amichne.kast.protocol.contract.SymbolKindDocument
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertInstanceOf
import org.junit.jupiter.api.Test

class PublicAffectedSubmodulesTest {
    private val file = "src/main/a.kt"
    private val current = "fun new() = 1\n"
    private val rename =
        "diff --git a/$file b/$file\n--- a/$file\n+++ b/$file\n@@ -1 +1 @@\n-fun old() = 1\n+fun new() = 1\n"
    private val row =
        AffectedReplyFixtures.declaration(
            ref = "exact:v5:N",
            kind = SymbolKindDocument.FUNCTION,
            name = "new",
            file = file,
            start = 0,
            end = current.length - 1,
        )
    private val listed = listingAction(file) to AffectedReplyFixtures.listed(file, row)
    private val uses =
        firstAction(SitesRequest("exact:v5:N", null, SitesCallableReferences.LISTED)) to SitesReplyFixtures.page()
    private val noOther = searchAction("old") to AffectedReplyFixtures.listed(file)
    private val notSpelled = spellingArguments(setOf("old")) to AffectedGitRun.Exited(1, ByteArray(0))

    private val unread = AffectedGitRun.Exited(128, ByteArray(0))
    private val spelling = spellingArguments(setOf("old"))

    @Test
    fun `a changed submodule that git cannot compare leaves the answer incomplete, is listed and retains no set`() {
        val report = collect(changed = listOf("libs/money"), search = AffectedGitRun.Exited(1, ByteArray(0)))

        assertEquals(listOf("CHANGED_SUBMODULES"), report.completeness.reasons)
        assertEquals(listOf("libs/money"), report.changedSubmodules)
        assertEquals(AffectedChangedSet.Unproven, report.changedSet)
        assertEquals(PublicShellExit.SEMANTIC, presentAffected(Refinement.Refined(report)).exit)
    }

    @Test
    fun `a submodule that spells no removed name leaves the answer complete`() {
        val report = collect(changed = emptyList(), search = AffectedGitRun.Exited(1, ByteArray(0)))

        assertEquals(emptyList<String>(), report.completeness.reasons)
        assertEquals(emptyList<String>(), report.changedSubmodules)
        assertInstanceOf(AffectedChangedSet.Retained::class.java, report.changedSet)
    }

    @Test
    fun `a submodule that git cannot search leaves a removed name unproven`() {
        val report = collect(changed = emptyList(), search = unread)

        assertEquals(listOf("REMOVED_SUBMODULES_UNSEARCHED:old"), report.completeness.reasons)
        assertInstanceOf(AffectedChangedSet.Retained::class.java, report.changedSet)
    }

    @Test
    fun `the text search reads the part of each submodule that the relation scope meets`() {
        val inside = spelledIn("libs/money", "." to spelling, "libs/" to spelling, "libs/money/" to spelling)
        val below = spelledIn("libs/money", "libs/money/src" to spellingArguments(setOf("old"), sourcesIn("src")))
        val colon = spelledIn("libs/money", "libs/money/:!d" to spellingArguments(setOf("old"), sourcesIn("./:!d")))

        assertEquals(List(3) { listOf("top.kt", "libs/money/A.kt") }, inside)
        assertEquals(listOf(listOf("top.kt", "libs/money/A.kt")), below)
        assertEquals(below, colon)
        assertEquals(
            listOf(listOf("top.kt"), listOf("top.kt")),
            spelledIn("libs/money", "src" to null, "libs/mon" to null),
        )
    }

    @Test
    fun `a submodule whose own submodules git did not list is not searched`() {
        val scope = AffectedRemovedScope(null, listOf(HeldSubmodule(submodule("libs/money"), SubmoduleIndex.UNREAD)))
        val git = ScriptedGit(spelling to AffectedGitRun.Exited(1, ByteArray(0)))

        val spelled = scope.spelled(git, "old", setOf("old"))

        git.assertConsumed()
        assertEquals(listOf(AffectedRemovedReason.SubmodulesUnsearched("old")), spelled.unsearched)
        assertEquals(Refinement.Refined(emptyList<String>()), spelled.files)
    }

    private fun sourcesIn(directory: String) = listOf("--", "$directory/*.kt", "$directory/*.kts", "$directory/*.java")

    /** The files that spell the name in the scope of each directory, with the run in the submodule [path] or none. */
    private fun spelledIn(path: String, vararg runs: Pair<String, List<String>?>): List<List<String>> =
        runs.map { (directory, run) ->
            val domain =
                CliSourceDomain(
                    sourceSets = null,
                    directory = directory,
                    sourcePolicy = CliSourcePolicy.PRODUCTION_AND_TEST,
                    generatedSources = CliGeneratedSources.INCLUDE,
                )
            val own = spellingArguments(setOf("old"), checkNotNull(removedPatterns(domain))) to exited("top.kt\u0000")
            val inside = run?.let { inSubmodule(path, it) to exited("A.kt\u0000") }
            val git = ScriptedGit(*listOfNotNull(own, inside).toTypedArray())
            val scope = AffectedRemovedScope(domain, listOf(HeldSubmodule(submodule(path), SubmoduleIndex.READ)))
            val spelled = scope.spelled(git, "old", setOf("old"))
            git.assertConsumed()
            assertEquals(emptyList<AffectedRemovedReason>(), spelled.unsearched)
            (spelled.files as? Refinement.Refined)?.value ?: throw AssertionError("refused: ${spelled.files}")
        }

    /**
     * The report for [rename] in a repository that holds one submodule, where each of [changed] has a change of its
     * source that git cannot show, and git answers the [search] for the removed name.
     */
    private fun collect(changed: List<String>, search: AffectedGitRun): AffectedReport {
        val edit = if (changed.isEmpty()) "data.yaml" else "A.kt"
        val git =
            ScriptedGit(
                listOf("rev-parse", "--verify", "--quiet", "main^{commit}") to exited("$AFFECTED_COMMIT\n"),
                diffArguments(AFFECTED_COMMIT) to exited(rename),
                untrackedArguments to exited(""),
                stagedArguments to exited(stagedSubmodule("libs/money")),
                changedEntryArguments(AFFECTED_COMMIT) to exited(""),
                inSubmodule("libs/money", stagedArguments) to exited("100644 $AFFECTED_COMMIT 0\tA.kt\u0000"),
                inSubmodule("libs/money", changedEntryArguments(AFFECTED_COMMIT)) to
                    exited(":100644 100644 1111111 0000000 M\u0000$edit\u0000"),
                inSubmodule("libs/money", untrackedArguments) to exited(""),
                *listOf(inSubmodule("libs/money", diffArguments(AFFECTED_COMMIT)) to unread)
                    .filter { changed.isNotEmpty() }
                    .toTypedArray(),
                notSpelled,
                inSubmodule("libs/money", spelling) to search,
            )
        val set = changedSetAction(listOf("exact:v5:N")) to AffectedReplyFixtures.changedSet(row)
        val calls = listOf(listed, uses, noOther) + listOf(set).filter { changed.isEmpty() }
        val tool = ScriptedSites(*calls.toTypedArray())
        val collector =
            AffectedCollector(
                git = git,
                tool = tool,
                files = files(mapOf(file to current)),
                diagnostics = ScriptedDiagnostics(),
                readers = AffectedReaders.ONE,
            )
        val collected = collector.collect(AffectedRequest("main", null))
        git.assertConsumed()
        tool.assertConsumed()
        return (collected as? Refinement.Refined)?.value ?: throw AssertionError("refused: $collected")
    }
}
