package io.github.amichne.kast.cli.publicshell

import io.github.amichne.kast.appserver.query.PublicToolCanonical
import io.github.amichne.kast.appserver.query.PublicToolContract
import io.github.amichne.kast.cli.rpc.RecipeCallers
import io.github.amichne.kast.cli.rpc.RecipePageFixtures
import io.github.amichne.kast.cli.rpc.SitesReplyFixtures
import io.github.amichne.kast.cli.rpc.fixtureValue
import io.github.amichne.kast.cli.rpc.recipeResult
import io.github.amichne.kast.kernel.Refinement
import io.github.amichne.kast.protocol.contract.BoundedProtocolList
import io.github.amichne.kast.protocol.contract.CompletenessGap
import io.github.amichne.kast.protocol.contract.ConventionSearchGapDocument
import io.github.amichne.kast.protocol.contract.ProtocolText
import io.github.amichne.kast.protocol.contract.QueryAcceptedCompletenessDocument
import io.github.amichne.kast.protocol.contract.QueryCompletionCauseDocument
import io.github.amichne.kast.protocol.contract.QueryCompletionEvidenceDocument
import io.github.amichne.kast.protocol.contract.QueryReferenceDocument
import io.github.amichne.kast.protocol.contract.QueryRelationOmissionDocument
import io.github.amichne.kast.protocol.contract.QueryRunRequest
import io.github.amichne.kast.protocol.contract.RelationKindDocument
import io.github.amichne.kast.protocol.contract.RelationLimitationDocument
import io.github.amichne.kast.protocol.contract.RelationOmissionCauseDocument
import io.github.amichne.kast.protocol.contract.RelationOmissionDocument
import io.github.amichne.kast.protocol.contract.RelationOmissionLocationDocument
import io.github.amichne.kast.protocol.contract.RelationOmissionMeasurementDocument
import io.github.amichne.kast.protocol.contract.RelationOmissionSamplesDocument
import io.github.amichne.kast.protocol.contract.RelationProviderDocument
import io.github.amichne.kast.protocol.registry.PublicToolIdentity
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertInstanceOf
import org.junit.jupiter.api.Test

/** Every public command that sends a complete-only query accepts a partial answer only when it asks for one. */
class PublicAcceptedCompletenessTest {
    private val partial = "--accepted-completeness=partial"
    private val file = "val a = Target()\n"
    private val files = SitesFiles { if (it == "A.kt") file.toByteArray() else null }

    @Test
    fun `a query run accepts only a complete answer unless it asks for a partial one`() {
        val base = listOf("query", "--ref", "exact:v5:T", "--relation", "references", "--output", "occurrences")
        assertEquals(QueryAcceptedCompletenessDocument.COMPLETE, admitted(base).acceptedCompleteness)
        assertEquals(QueryAcceptedCompletenessDocument.PARTIAL, admitted(base + partial).acceptedCompleteness)
        assertEquals(
            QueryAcceptedCompletenessDocument.COMPLETE,
            admitted(base + "--accepted-completeness=complete").acceptedCompleteness,
        )
        for (invalid in listOf("--accepted-completeness=PARTIAL", "--accepted-completeness=qualified")) assertEquals(
            Refinement.Rejected(PublicCliArgumentFailure.INVALID_VALUE),
            parsePublicCliArguments(base + invalid),
            invalid,
        )
    }

    @Test
    fun `affected and impact carry the accepted answer, and each defaults to a complete one`() {
        val affected = listOf("report", "affected", "--base", "origin/main")
        assertEquals(
            CliAcceptedCompleteness.PARTIAL,
            (parsed(affected + partial) as PublicCliCommand.Affected).request.acceptedCompleteness,
        )
        assertEquals(
            CliAcceptedCompleteness.COMPLETE,
            (parsed(affected) as PublicCliCommand.Affected).request.acceptedCompleteness,
        )
        val impact = listOf("report", "impact", "--ref", "exact:v5:A")
        val accepting = (parsed(impact + partial) as PublicCliCommand.Impact).request
        assertEquals(CliAcceptedCompleteness.PARTIAL, accepting.acceptedCompleteness)
        assertEquals(CliAcceptedCompleteness.PARTIAL, (callersAction(accepting) as CliAction.Run).acceptedCompleteness)
        assertEquals(
            CliAcceptedCompleteness.COMPLETE,
            (parsed(impact) as PublicCliCommand.Impact).request.acceptedCompleteness,
        )
    }

    @Test
    fun `sites and callers carry the accepted answer, and the source uses of callers stay complete-only`() {
        val sites = parsed(listOf("report", "sites", "--ref", "exact:v5:T", partial)) as PublicCliCommand.Sites
        assertEquals(CliAcceptedCompleteness.PARTIAL, sites.request.acceptedCompleteness)
        assertEquals(
            CliAcceptedCompleteness.PARTIAL,
            (firstAction(sites.request) as CliAction.Run).acceptedCompleteness,
        )
        val callers = parsed(listOf("report", "callers", "--ref", "exact:v5:T", partial)) as PublicCliCommand.Callers
        assertEquals(
            CliAcceptedCompleteness.PARTIAL,
            (callersRunAction(callers.request) as CliAction.Run).acceptedCompleteness,
        )
        val plain = parsed(listOf("report", "sites", "--ref", "exact:v5:T")) as PublicCliCommand.Sites
        assertEquals(CliAcceptedCompleteness.COMPLETE, plain.request.acceptedCompleteness)
    }

    @Test
    fun `a complete-only sites read passes a refusal before the read through unchanged`() {
        val request = SitesRequest("exact:v5:T", domain = null)
        val refusal = RecipePageFixtures.rejected(refused())
        val tool = ScriptedSites(firstAction(request) to refusal)

        val outcome = SitesCollector(tool, files).collect(request)

        tool.assertConsumed()
        val passed = assertInstanceOf(SitesStop.Passed::class.java, outcome)
        val document = Json.parseToJsonElement(passed.output.text).jsonObject.getValue("document").jsonObject
        assertEquals("RERUN_ACCEPTING_PARTIAL", document.getValue("next_action").jsonPrimitive.content)
        assertEquals(PublicShellExit.SEMANTIC, passed.output.exit)
    }

    @Test
    fun `a sites read that accepts a partial answer lists the confirmed sites as partial with the unproven gap`() {
        val request = SitesRequest("exact:v5:T", domain = null, acceptedCompleteness = CliAcceptedCompleteness.PARTIAL)
        val tool =
            ScriptedSites(
                firstAction(request) to RecipePageFixtures.rejected(RecipeCallers.rejection(recipeResult)),
                retainedCallersAction(recipeResult.value) to
                    SitesReplyFixtures.page(SitesReplyFixtures.reference("A.kt", file.indexOf("Target"))),
            )

        val outcome = SitesCollector(tool, files).collect(request)

        tool.assertConsumed()
        val report = assertInstanceOf(SitesOutcome.Reported::class.java, outcome).report
        assertEquals(CompletenessState.PARTIAL, report.completeness.state)
        assertEquals(CompletenessGap.PARTIAL_REPLY, report.completeness.gaps.last())
        assertEquals(listOf("A.kt" to 1), report.sites.map { it.file to it.line })
        assertEquals(PublicShellExit.SEMANTIC, presentSites(outcome).exit)
    }

    @Test
    fun `a sites read that accepts a partial answer reports its confirmed sites as partial and exits 10`() {
        val request = SitesRequest("exact:v5:T", domain = null, acceptedCompleteness = CliAcceptedCompleteness.PARTIAL)
        val tool =
            ScriptedSites(
                firstAction(request) to
                    SitesReplyFixtures.partialAnswer(SitesReplyFixtures.reference("A.kt", file.indexOf("Target")))
            )

        val outcome = SitesCollector(tool, files).collect(request)

        tool.assertConsumed()
        val report = assertInstanceOf(SitesOutcome.Reported::class.java, outcome).report
        assertEquals(CompletenessState.PARTIAL, report.completeness.state)
        assertEquals(CompletenessGap.PARTIAL_REPLY, report.completeness.gaps.last())
        assertEquals(listOf("A.kt" to 1), report.sites.map { it.file to it.line })
        assertEquals(PublicShellExit.SEMANTIC, presentSites(outcome).exit)
    }

    private fun parsed(argv: List<String>): PublicCliCommand =
        (parsePublicCliArguments(argv) as Refinement.Refined).value

    private fun admitted(argv: List<String>): QueryRunRequest.Run {
        val query = parsed(argv) as PublicCliCommand.Query
        val admitted =
            PublicToolContract.admit(PublicToolIdentity.QUERY_SYMBOLS, arguments(query)) as Refinement.Refined
        return (admitted.value.canonical as PublicToolCanonical.Query).request as QueryRunRequest.Run
    }

    /** A complete-only references query that is known to be partial before its read. */
    private fun refused() =
        RecipeCallers.rejection(recipeResult)
            .copy(
                cause = QueryCompletionCauseDocument.OmittedEvidence,
                evidence = QueryCompletionEvidenceDocument.Refused(BoundedProtocolList.create(listOf(gap())).value()),
            )

    private fun gap() =
        QueryRelationOmissionDocument(
            QueryReferenceDocument.ExactSymbol(ProtocolText.parse("exact:v5:T").value()),
            RelationKindDocument.REFERENCES,
            RelationOmissionDocument.create(
                    RelationProviderDocument.INTELLIJ_REFERENCES_V2,
                    RelationLimitationDocument.PROVIDER_INCOMPLETE,
                    RelationOmissionMeasurementDocument.UnmeasuredOnPage,
                    RelationOmissionSamplesDocument.complete(
                            BoundedProtocolList.create(emptyList<RelationOmissionLocationDocument>()).value()
                        )
                        .value(),
                    RelationOmissionCauseDocument.ConventionSearch(ConventionSearchGapDocument.CompiledDeclaration),
                )
                .value(),
        )

    private fun <Value, Failure> Refinement<Value, Failure>.value(): Value = fixtureValue()
}
