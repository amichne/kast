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

    @Test
    fun `a changed submodule leaves the answer incomplete, is listed and retains no set`() {
        val report = collect(changed = listOf("libs/money"))

        assertEquals(
            listOf("CHANGED_SUBMODULES", "REMOVED_SUBMODULES_UNSEARCHED:old"),
            report.completeness.reasons,
        )
        assertEquals(listOf("libs/money"), report.changedSubmodules)
        assertEquals(AffectedChangedSet.Unproven, report.changedSet)
        assertEquals(PublicShellExit.SEMANTIC, presentAffected(Refinement.Refined(report)).exit)
    }

    @Test
    fun `a submodule without a change can still use a removed name`() {
        val report = collect(changed = emptyList())

        assertEquals(listOf("REMOVED_SUBMODULES_UNSEARCHED:old"), report.completeness.reasons)
        assertEquals(emptyList<String>(), report.changedSubmodules)
        assertInstanceOf(AffectedChangedSet.Retained::class.java, report.changedSet)
    }

    @Test
    fun `only a submodule that the relation scope meets leaves a removed name unproven`() {
        fun meets(directory: String): Boolean {
            val domain =
                CliSourceDomain(
                    sourceSets = null,
                    directory = directory,
                    sourcePolicy = CliSourcePolicy.PRODUCTION_AND_TEST,
                    generatedSources = CliGeneratedSources.INCLUDE,
                )
            return AffectedRemovedScope(domain, submodules("libs/money")).unproven("old").isNotEmpty()
        }

        assertEquals(listOf(true, true, true), listOf(".", "libs/", "libs/money/src").map(::meets))
        assertEquals(listOf(false, false), listOf("src", "libs/mon").map(::meets))
        assertEquals(emptyList<AffectedRemovedReason>(), AffectedRemovedScope(null, emptyList()).unproven("old"))
    }

    /** The report for [rename] in a repository that holds one submodule, and where each of [changed] has a change. */
    private fun collect(changed: List<String>): AffectedReport {
        val git =
            ScriptedGit(
                listOf("rev-parse", "--verify", "--quiet", "main^{commit}") to exited("$AFFECTED_COMMIT\n"),
                diffArguments(AFFECTED_COMMIT) to exited(rename),
                untrackedArguments to exited(""),
                stagedArguments to exited(stagedSubmodule("libs/money")),
                changedEntryArguments(AFFECTED_COMMIT) to
                    exited(changed.joinToString("") { ":160000 160000 1111111 1111111 M\u0000$it\u0000" }),
                notSpelled,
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
