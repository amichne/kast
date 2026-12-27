package io.github.amichne.kast.cli.publicshell

import io.github.amichne.kast.cli.rpc.AffectedReplyFixtures
import io.github.amichne.kast.cli.rpc.SitesReplyFixtures
import io.github.amichne.kast.cli.rpc.ToolRpcReply
import io.github.amichne.kast.kernel.Refinement
import io.github.amichne.kast.protocol.contract.SymbolKindDocument
import kotlinx.serialization.json.Json
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test

class PublicAffectedSupersTest {
    private val kotlinOverride = "package demo\nclass Impl : Store {\n    override fun save() = 2\n}\n"
    private val kotlinPlain = "package demo\nclass Impl {\n    fun save() = 2\n}\n"
    private val java = "class Impl implements Store {\n    // Saves.\n    public int save() { return 2; }\n}\n"

    private val member =
        AffectedReplyFixtures.declaration(
            "exact:v5:T",
            SymbolKindDocument.FUNCTION,
            "save",
            "src/main/Store.kt",
            10,
            20,
            AffectedReplyFixtures.function("demo.Store.save"),
        )

    private fun uses(reference: String, vararg sites: Pair<String, Int>): Pair<CliAction, ToolRpcReply> =
        firstAction(SitesRequest(reference, null, SitesCallableReferences.LISTED, SitesAccounting.OMITTED)) to
            SitesReplyFixtures.page(
                *sites.map { (file, start) -> SitesReplyFixtures.reference(file, start) }.toTypedArray()
            )

    /** [file] holds [text] and adds its third line, which holds the declaration `save`. */
    private fun collect(file: String, text: String, vararg calls: Pair<CliAction, ToolRpcReply>): AffectedReport {
        val line = text.lines()[2]
        // The line is added, so no line is removed and no removed declaration is looked for.
        val diff = "diff --git a/$file b/$file\n--- a/$file\n+++ b/$file\n@@ -2,0 +3 @@\n+$line\n"
        val start = text.indexOf(line) + line.length - line.trimStart().length
        val end = text.indexOf('\n', start)
        val save =
            AffectedReplyFixtures.declaration("exact:v5:A", SymbolKindDocument.FUNCTION, "save", file, start, end)
        val git = git(diff)
        val tool =
            ScriptedSites(
                listingAction(file) to AffectedReplyFixtures.listed(file, save),
                *calls,
                // The diff does not change an overridden member, so the set holds the changed declaration alone.
                changedSetAction(listOf("exact:v5:A")) to AffectedReplyFixtures.changedSet(save),
            )
        val sources = mapOf(file to text, "src/main/Use.kt" to "use()\n")
        val collected =
            AffectedCollector(git, tool, files(sources), ScriptedDiagnostics(), AffectedReaders.ONE)
                .collect(AffectedRequest("main", null))
        git.assertConsumed()
        tool.assertConsumed()
        return (collected as? Refinement.Refined)?.value ?: throw AssertionError("refused: $collected")
    }

    @Test
    fun `an override lists the uses of the member it overrides`() {
        val report =
            collect(
                "src/main/a.kt",
                kotlinOverride,
                supersAction("exact:v5:A") to AffectedReplyFixtures.overridden(member),
                uses("exact:v5:A", "src/main/a.kt" to kotlinOverride.indexOf("save")),
                uses("exact:v5:T", "src/main/Use.kt" to 0),
            )

        assertEquals(true to emptyList<String>(), report.completeness.proven() to report.completeness.reasons)
        val (own, inherited) = report.changed
        assertEquals(Triple("save", 1, 0), Triple(own.name, own.usesInDiff, own.production.size))
        val encoded = sitesReportJson.encodeToString(AffectedEntry.serializer(), inherited)
        assertEquals(compact(resource("affected/override.expected.json")), encoded)
    }

    @Test
    fun `a Kotlin declaration without override reads no supers`() {
        val report = collect("src/main/a.kt", kotlinPlain, uses("exact:v5:A", "src/main/Use.kt" to 0))

        assertEquals(true to listOf("save"), report.completeness.proven() to report.changed.map(AffectedEntry::name))
    }

    @Test
    fun `a Java method is always read, as Java marks no override`() {
        val report =
            collect(
                "src/main/Impl.java",
                java,
                supersAction("exact:v5:A") to AffectedReplyFixtures.overridden(member),
                uses("exact:v5:A", "src/main/Use.kt" to 0),
                uses("exact:v5:T", "src/main/Use.kt" to 0),
            )

        assertEquals(listOf("save", "demo.Store.save"), report.changed.map(AffectedEntry::name))
    }

    @Test
    fun `an unproven supers list leaves the answer incomplete and lists no member`() {
        val report =
            collect(
                "src/main/a.kt",
                kotlinOverride,
                supersAction("exact:v5:A") to AffectedReplyFixtures.overriddenIncomplete(member),
                uses("exact:v5:A", "src/main/Use.kt" to 0),
            )

        assertEquals(
            false to listOf("SUPERS_INCOMPLETE:save"),
            report.completeness.proven() to report.completeness.reasons,
        )
        assertEquals(listOf("save"), report.changed.map(AffectedEntry::name))
    }

    @Test
    fun `a member without a signature stops the walk with its refusal`() {
        val unsigned =
            AffectedReplyFixtures.declaration(
                "exact:v5:T",
                SymbolKindDocument.FUNCTION,
                "save",
                "src/main/Store.kt",
                10,
                20,
            )
        val report =
            collect(
                "src/main/a.kt",
                kotlinOverride,
                supersAction("exact:v5:A") to AffectedReplyFixtures.overridden(unsigned),
                uses("exact:v5:A", "src/main/Use.kt" to 0),
            )

        assertEquals(listOf("SUPERS_REJECTED:SIGNATURE_UNAVAILABLE"), report.completeness.reasons)
        assertEquals(listOf("save"), report.changed.map(AffectedEntry::name))
    }

    private fun compact(text: String) = Json.encodeToString(Json.parseToJsonElement(text))

    private fun resource(name: String) = checkNotNull(javaClass.getResource("/$name")).readText()
}
