package io.github.amichne.kast.cli.publicshell

import io.github.amichne.kast.cli.CliExit
import io.github.amichne.kast.cli.direct.KastDirectToolSession
import io.github.amichne.kast.cli.rpc.RecipePageFixtures
import io.github.amichne.kast.cli.rpc.ToolRpcReply
import io.github.amichne.kast.coordinator.DaemonCanonicalRead
import io.github.amichne.kast.distribution.managed.CanonicalRootDiscovery
import io.github.amichne.kast.distribution.managed.canonicalRootFixture
import io.github.amichne.kast.kernel.Refinement
import io.github.amichne.kast.protocol.contract.QueryRunRejection
import io.github.amichne.kast.protocol.contract.RuleWaiverTerms
import io.github.amichne.kast.protocol.contract.WaivedCallDocument
import io.github.amichne.kast.protocol.registry.PublicToolIdentity
import io.github.amichne.kast.protocol.wire.presentation.CanonicalJsonDocument
import java.io.InputStream
import java.nio.file.Files
import java.nio.file.Path
import java.time.LocalDate
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonObject
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir

/** A plan keeps the calls that `kast rule check` reports as waived with the same rule, baseline and date. */
internal class PublicCallReplacementWaiverTest : RuleBaselineCase() {
    private val terms = RuleWaiverTerms("team-orders", "The new writer has no batch call yet.", "2027-03-31")
    private val keys = keyReads(arrayOf(ONCE, TWICE)).map { (_, reply) -> reply }
    private val oneMore = call("save(\"4\")", TWICE)

    /** `once` has an entry and `twice` has a waiver. An entry names nobody who needs the old call. */
    @Test
    fun `the Host gets each waived call with its terms and no other call`(@TempDir temporary: Path) {
        for (today in listOf(TODAY, LAST_DAY)) {
            val run = run(temporary, listOf(page(*old)) + keys, today)

            assertEquals(PublicShellExit.COMPLETE, run.output.exit)
            assertEquals(
                listOf(old[1], old[2]).map { it.occurrence.occurrence.candidateSelector },
                run.waived.map { it.call },
            )
            assertEquals(setOf(terms), run.waived.map { it.waiver }.toSet())
        }
    }

    @Test
    fun `a waiver that is over or that has more calls keeps no call`(@TempDir temporary: Path) {
        val replies = listOf(page(*old)) + keys
        assertEquals(emptyList<WaivedCallDocument>(), run(temporary, replies, LAST_DAY.plusDays(1)).waived)
        val more = run(temporary, listOf(page(*old, oneMore)) + keys, TODAY)
        assertEquals(emptyList<WaivedCallDocument>(), more.waived)
    }

    /** The query ends the run, so no plan can treat a waived call as open. */
    @Test
    fun `a check that Kast cannot run gives no plan`(@TempDir temporary: Path) {
        val run = run(temporary, listOf(RecipePageFixtures.rejected(QueryRunRejection.WorkspaceNotReady)), TODAY)

        assertTrue(run.output.exit != PublicShellExit.COMPLETE)
        assertEquals(emptyList<DaemonCanonicalRead>(), run.reads)
        assertPublished("edit.plan-call-replacement", run.output.text)
    }

    @Test
    fun `the published schema admits a plan with a waived call and a refusal of the check`(@TempDir temporary: Path) {
        assertPublished(
            "edit.plan-call-replacement",
            run(temporary, listOf(page(*old)) + keys, TODAY).output.text,
        )
        assertPublished(
            "edit.plan-call-replacement",
            presentSites(SitesStop.Refused(SitesRefusalReason.CALLER_KEYS_PARTIAL)).text,
        )
    }

    @Test
    fun `a rule about another function starts no session`(@TempDir temporary: Path) {
        val diagnostics = mutableListOf<String>()
        val output =
            preparePublicCli(
                argv = arguments,
                input = InputStream.nullInputStream(),
                directory = written(temporary, recipe.replace("shop.save", "shop.load")),
                session = { _ -> error("A rule about another function opened a session") },
                diagnostic = { diagnostics += it },
            )
        assertEquals(PublicShellExit.INPUT, output.exit)
        assertTrue("RULE_FOR_OTHER_FUNCTION" in diagnostics.single(), diagnostics.toString())
    }

    @Test
    fun `a rule and its baseline go together`() {
        val base = listOf("edit", "plan-call-replacement", "--request", "recipe.json")
        assertEquals(
            Refinement.Refined(
                PublicCliCommand.PlanCallReplacement(
                    PublicCliWorkspace.Current,
                    PublicCliInput.File("recipe.json"),
                    PublicCliWaivers.OfRule("rule.json", "baseline.json"),
                )
            ),
            parsePublicCliArguments(base + listOf("--rule", "rule.json", "--baseline", "baseline.json")),
        )
        for (rest in
            listOf(
                listOf("--rule", "rule.json"),
                listOf("--baseline", "baseline.json"),
                listOf("--rule", "", "--baseline", "baseline.json"),
                listOf("--rule", "rule.json", "--baseline", ""),
            )) assertTrue(parsePublicCliArguments(base + rest) is Refinement.Rejected, rest.toString())
    }

    private class Run(val output: PublicPreparedOutput, val reads: List<DaemonCanonicalRead>) {
        val waived: List<WaivedCallDocument>
            get() = reads.filterIsInstance<DaemonCanonicalRead.CallReplacementPlan>().single().request.waived.values
    }

    // Budget: each reply is scripted at the seams of the session; no child, IDE, or socket.
    private fun run(temporary: Path, replies: List<ToolRpcReply>, today: LocalDate): Run {
        val directory = written(temporary, recipe)
        val remaining = ArrayDeque(replies)
        val reads = mutableListOf<DaemonCanonicalRead>()
        val output =
            preparePublicCli(
                argv = arguments,
                input = InputStream.nullInputStream(),
                directory = directory,
                session = { _ ->
                    KastDirectToolSession(
                        tools = setOf(PublicToolIdentity.QUERY_SYMBOLS),
                        root = { CanonicalRootDiscovery.Discovered(canonicalRootFixture(directory)) },
                        invokePublic = { remaining.removeFirst().exit() },
                        beginInvocation = { AutoCloseable {} },
                        invokeCanonical = { read ->
                            reads += read
                            CliExit.Complete(document(plan))
                        },
                    )
                },
                today = { today },
            )
        assertEquals(emptyList<ToolRpcReply>(), remaining.toList())
        return Run(output, reads)
    }

    private fun written(temporary: Path, recipe: String): Path {
        val directory = temporary.toRealPath()
        Files.writeString(directory.resolve("recipe.json"), recipe)
        Files.writeString(directory.resolve("rule.json"), RuleFixtures.rule)
        Files.writeString(directory.resolve("baseline.json"), RuleFixtures.text("rule-baseline", "waived"))
        return directory
    }

    private fun ToolRpcReply.exit(): CliExit =
        when (this) {
            is ToolRpcReply.Complete -> CliExit.Complete(document(document))
            is ToolRpcReply.Qualified -> CliExit.Qualified(document(document))
            is ToolRpcReply.RejectedDocument -> CliExit.OperationRejected(document(document))
            is ToolRpcReply.Rejected,
            is ToolRpcReply.Catalog -> error("No query of a check gives $this")
        }

    private fun document(value: JsonObject) = CanonicalJsonDocument.generated(JsonObject.serializer()).create(value)

    private val recipe =
        RuleFixtures.text("call-replacement-plan", "recipe")
            .replace("legacy.legacyFetch:(kotlin.String,kotlin.String?)", "shop.save:(kotlin.String)")
    private val plan = Json.parseToJsonElement(RuleFixtures.text("call-replacement-plan", "waived-plan")).jsonObject
    private val arguments =
        listOf("edit", "plan-call-replacement", "--request", "recipe.json") +
            listOf("--rule", "rule.json", "--baseline", "baseline.json", "--json")
}
