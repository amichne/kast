package io.github.amichne.kast.cli.publicshell

import io.github.amichne.kast.cli.rpc.RecipeCallers
import io.github.amichne.kast.cli.rpc.RecipePageFixtures
import io.github.amichne.kast.cli.rpc.SitesReplyFixtures
import io.github.amichne.kast.cli.rpc.ToolRpcReply
import io.github.amichne.kast.cli.rpc.callableReference
import io.github.amichne.kast.cli.rpc.deferObservation
import io.github.amichne.kast.cli.rpc.firstRows
import io.github.amichne.kast.cli.rpc.lastPage
import io.github.amichne.kast.cli.rpc.recipeResult
import io.github.amichne.kast.cli.rpc.retained
import io.github.amichne.kast.cli.rpc.withCallableReferences
import io.github.amichne.kast.cli.rpc.withLocatedOmission
import io.github.amichne.kast.protocol.contract.CompletenessGap
import io.github.amichne.kast.protocol.contract.QueryCallableReferenceDocument
import io.github.amichne.kast.protocol.contract.QueryCallableReferenceReasonDocument
import io.github.amichne.kast.protocol.contract.QueryCallbackFlowCauseDocument
import io.github.amichne.kast.protocol.contract.QueryCallbackGraphCauseDocument
import io.github.amichne.kast.protocol.contract.QueryCompletionUnprovenReason
import io.github.amichne.kast.protocol.contract.QueryDeclaredEffectSetsDocument
import io.github.amichne.kast.protocol.contract.QueryResultItemDocument
import io.github.amichne.kast.protocol.contract.RelationLimitationDocument
import io.github.amichne.kast.protocol.contract.RelationReferenceContextDocument
import io.github.amichne.kast.protocol.wire.presentation.RelationCallerAttributionCliDocument
import kotlinx.serialization.json.Json
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertInstanceOf
import org.junit.jupiter.api.Test

class PublicCallersTest {
    private val request =
        CallersRequest("exact:v5:T", domain = null, declaredEffects = QueryDeclaredEffectSetsDocument.All)

    /** Three lines of 49 characters: offsets 0..49 are on line 1, 50..99 on line 2 and 100..149 on line 3. */
    private val steps = listOf("a", "b", "c").joinToString("") { it.repeat(49) + "\n" }
    private val files = SitesFiles { file -> if (file == "Steps.kt") steps.toByteArray() else null }

    private fun collect(vararg calls: Pair<CliAction, ToolRpcReply>): CallersOutcome {
        val tool = ScriptedSites(*calls)
        val outcome = CallersCollector(tool, files).collect(request)
        tool.assertConsumed()
        return outcome
    }

    private fun occurrences(
        rows: List<QueryResultItemDocument>,
        vararg references: QueryCallableReferenceDocument,
    ): ToolRpcReply =
        RecipePageFixtures.complete(
            retained(RecipeCallers.occurrences, rows).withCallableReferences(*references).firstRows(rows.size)
        )

    private val unsupported =
        QueryCallableReferenceReasonDocument.Unproven(
            QueryCallbackGraphCauseDocument.Unavailable(QueryCallbackFlowCauseDocument.UNSUPPORTED_CALLBACK_SUPPLY)
        )

    private fun sitesOf(report: CallersReport): List<Pair<Int, RelationCallerAttributionCliDocument>> =
        report.callers.single().sites.map { it.line to it.attribution }

    @Test
    fun `a complete answer groups each caller's calls on their lines with their attribution`() {
        val reference = callableReference("Steps.kt", 120, QueryCallableReferenceReasonDocument.FunctionValue)
        val outcome = collect(callersRunAction(request) to occurrences(RecipeCallers.occurrenceRows, reference))

        val report = assertInstanceOf(CallersReport.Complete::class.java, (outcome as CallersOutcome.Reported).report)
        // A callable reference that no caller row credits is listed on its line with Kast's reason.
        assertEquals(
            listOf(CallersCallableReference("Steps.kt", 3, QueryCallableReferenceReasonDocument.FunctionValue)),
            report.callableReferenceSites,
        )
        assertEquals(0, report.unlistedCallableReferences)
        assertEquals("demo.Steps.run", report.callers.single().caller)
        assertEquals("exact:v5:run", report.callers.single().ref)
        assertEquals(recipeResult.value, report.result)
        assertEquals(listOf(1, 2), sitesOf(report).map { it.first })
        assertEquals(RelationCallerAttributionCliDocument.Lexical, sitesOf(report)[0].second)
        assertInstanceOf(RelationCallerAttributionCliDocument.CallbackInvoker::class.java, sitesOf(report)[1].second)
        val presented = presentCallers(outcome)
        assertEquals(PublicShellExit.COMPLETE, presented.exit)
        assertEquals(compact(resource("callers/complete.expected.json")), presented.text)
    }

    @Test
    fun `an unproven callback graph keeps the proven callers and lists every source use in the same scope`() {
        val outcome =
            collect(
                callersRunAction(request) to RecipePageFixtures.rejected(RecipeCallers.rejection(recipeResult)),
                retainedCallersAction(recipeResult.value) to
                    occurrences(
                        listOf(RecipeCallers.occurrenceRows.first()),
                        callableReference("Steps.kt", 60, unsupported),
                    ),
                firstAction(SitesRequest(request.reference, request.domain)) to
                    SitesReplyFixtures.page(
                        SitesReplyFixtures.reference("Steps.kt", 20),
                        SitesReplyFixtures.reference(
                            "Steps.kt",
                            60,
                            RelationReferenceContextDocument.CALLABLE_REFERENCE,
                        ),
                        SitesReplyFixtures.reference("Steps.kt", 120),
                    ),
            )

        val report = assertInstanceOf(CallersReport.Incomplete::class.java, (outcome as CallersOutcome.Reported).report)
        assertEquals(
            ReportCompleteness.of(
                CallersGap.Unproven(QueryCompletionUnprovenReason.CALLBACK_GRAPH_UNPROVEN),
                listOf(CompletenessGap.NOT_EXHAUSTIVE),
            ),
            report.completeness,
        )
        assertEquals(listOf(1 to RelationCallerAttributionCliDocument.Lexical), sitesOf(report))
        assertEquals(listOf(CallersCallableReference("Steps.kt", 2, unsupported)), report.callableReferenceSites)
        val uses = assertInstanceOf(CallersSourceUses.Listed::class.java, report.sourceUses)
        // The uses at the proven call and at the listed callable reference are accounted for; only the use without a
        // proven caller is listed.
        assertEquals(listOf("Steps.kt" to 3), uses.sites.map { it.file to it.line })
        assertEquals(2, uses.accounted)
        assertEquals(PublicShellExit.SEMANTIC, presentCallers(outcome).exit)
        assertEquals(compact(resource("callers/unproven.expected.json")), presentCallers(outcome).text)
    }

    @Test
    fun `a callers query that accepts a partial answer lists its confirmed callers and exits 10`() {
        val accepting = request.copy(acceptedCompleteness = CliAcceptedCompleteness.PARTIAL)
        val tool =
            ScriptedSites(
                callersRunAction(accepting) to
                    RecipePageFixtures.partialAnswer(
                        retained(RecipeCallers.occurrences, listOf(RecipeCallers.occurrenceRows.first())).firstRows(1)
                    ),
                firstAction(SitesRequest(request.reference, request.domain)) to
                    SitesReplyFixtures.page(SitesReplyFixtures.reference("Steps.kt", 20)),
            )
        val outcome = CallersCollector(tool, files).collect(accepting)
        tool.assertConsumed()

        val report = assertInstanceOf(CallersReport.Incomplete::class.java, (outcome as CallersOutcome.Reported).report)
        assertEquals(
            ReportCompleteness.of(
                CallersGap.Unproven(QueryCompletionUnprovenReason.CALLBACK_GRAPH_UNPROVEN),
                listOf(CompletenessGap.NOT_EXHAUSTIVE),
            ),
            report.completeness,
        )
        assertEquals(listOf(1 to RelationCallerAttributionCliDocument.Lexical), sitesOf(report))
        assertEquals(PublicShellExit.SEMANTIC, presentCallers(outcome).exit)
    }

    @Test
    fun `a callable reference that Kast neither credits nor lists stays a source use without a proven caller`() {
        val outcome =
            collect(
                callersRunAction(request) to RecipePageFixtures.rejected(RecipeCallers.rejection(recipeResult)),
                retainedCallersAction(recipeResult.value) to occurrences(listOf(RecipeCallers.occurrenceRows.first())),
                firstAction(SitesRequest(request.reference, request.domain)) to
                    SitesReplyFixtures.page(
                        SitesReplyFixtures.reference("Steps.kt", 20),
                        SitesReplyFixtures.reference(
                            "Steps.kt",
                            120,
                            RelationReferenceContextDocument.CALLABLE_REFERENCE,
                        ),
                    ),
            )

        val report = assertInstanceOf(CallersReport.Incomplete::class.java, (outcome as CallersOutcome.Reported).report)
        assertEquals(emptyList<CallersCallableReference>(), report.callableReferenceSites)
        val uses = assertInstanceOf(CallersSourceUses.Listed::class.java, report.sourceUses)
        assertEquals(
            listOf(Triple("Steps.kt", 3, RelationReferenceContextDocument.CALLABLE_REFERENCE)),
            uses.sites.map { Triple(it.file, it.line, it.context) },
        )
    }

    @Test
    fun `source uses whose evidence stays deferred are not listed as every use`() {
        val retained = SitesReplyFixtures.withEvidence(listOf(SitesReplyFixtures.reference("Steps.kt", 120)))
        val deferred = RecipePageFixtures.complete(retained.lastPage().deferObservation())
        val outcome =
            collect(
                callersRunAction(request) to RecipePageFixtures.rejected(RecipeCallers.rejection(recipeResult)),
                retainedCallersAction(recipeResult.value) to occurrences(listOf(RecipeCallers.occurrenceRows.first())),
                firstAction(SitesRequest(request.reference, request.domain)) to deferred,
                evidenceAction(recipeResult.value, rows = 1, position = 0) to deferred,
            )

        val report = assertInstanceOf(CallersReport.Incomplete::class.java, (outcome as CallersOutcome.Reported).report)
        assertEquals(CallersSourceUses.NotComplete, report.sourceUses)
        assertEquals(PublicShellExit.SEMANTIC, presentCallers(outcome).exit)
    }

    @Test
    fun `a qualified answer keeps its proven callers and names the qualification`() {
        val qualified =
            RecipePageFixtures.incomplete(
                retained(RecipeCallers.occurrences, RecipeCallers.occurrenceRows).firstRows(2)
            )
        val outcome =
            collect(
                callersRunAction(request) to qualified,
                firstAction(SitesRequest(request.reference, request.domain)) to
                    SitesReplyFixtures.page(SitesReplyFixtures.reference("Steps.kt", 20)),
            )

        val report = assertInstanceOf(CallersReport.Incomplete::class.java, (outcome as CallersOutcome.Reported).report)
        assertEquals(
            ReportCompleteness.of(CallersGap.Qualified, listOf(CompletenessGap.NOT_EXHAUSTIVE)),
            report.completeness,
        )
        assertEquals(listOf(1, 2), report.callers.single().sites.map { it.line })
        assertEquals(PublicShellExit.SEMANTIC, presentCallers(outcome).exit)
    }

    @Test
    fun `an incomplete answer names the file and range of each unresolved target`() {
        val qualified =
            RecipePageFixtures.incomplete(
                retained(RecipeCallers.occurrences, RecipeCallers.occurrenceRows)
                    .withLocatedOmission("Steps.kt", 120, 128, RelationLimitationDocument.UNRESOLVED_TARGET)
                    .firstRows(2)
            )
        val outcome =
            collect(
                callersRunAction(request) to qualified,
                firstAction(SitesRequest(request.reference, request.domain)) to
                    SitesReplyFixtures.page(SitesReplyFixtures.reference("Steps.kt", 20)),
            )

        val report = assertInstanceOf(CallersReport.Incomplete::class.java, (outcome as CallersOutcome.Reported).report)
        val sample = report.omissionSamples.listed.values.single()
        assertEquals(
            listOf("Steps.kt", 120, 128, RelationLimitationDocument.UNRESOLVED_TARGET),
            listOf(sample.file.value, sample.start.value, sample.end.value, sample.reason),
        )
        assertEquals(
            compact(resource("callers/qualified-omission.expected.json")),
            presentCallers(outcome).text,
        )
    }

    @Test
    fun `the callers query carries the scope and the sets, and the source uses carry only the scope`() {
        val scoped =
            request.copy(
                domain = CliSourceDomain(null, "src/main", CliSourcePolicy.PRODUCTION_ONLY, CliGeneratedSources.INCLUDE)
            )
        assertEquals(
            CliAction.Run(
                source = CliSource.References(listOf("exact:v5:T")),
                steps = listOf(CliExpandRelation(CliRelation.CALLERS, scoped.domain)),
                terminalStep = CliTerminal.Emit(CliOutput.Occurrences),
                retention = CliRetention.RETAIN,
                executionBudget = sitesBudget,
                declaredEffects = QueryDeclaredEffectSetsDocument.All,
            ),
            callersRunAction(scoped),
        )
    }

    private fun compact(text: String) = Json.encodeToString(Json.parseToJsonElement(text))

    private fun resource(name: String) = checkNotNull(javaClass.getResource("/$name")).readText()
}
