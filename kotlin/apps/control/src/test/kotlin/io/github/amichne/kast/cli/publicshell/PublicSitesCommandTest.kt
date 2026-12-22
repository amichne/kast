package io.github.amichne.kast.cli.publicshell

import io.github.amichne.kast.cli.rpc.fixtureValue
import io.github.amichne.kast.cli.rpc.recipeResult
import io.github.amichne.kast.kernel.Refinement
import io.github.amichne.kast.protocol.contract.QueryResultCursor
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonObject
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test

class PublicSitesCommandTest {
    private val result = recipeResult.value
    private val budget = listOf("--max-returned-bytes", "16000000", "--max-results", "1000")

    @Test
    fun `each composed action equals the lowered flags of the query the recipe shell ran`() {
        val scoped =
            SitesRequest(
                "exact:v5:T",
                CliSourceDomain(
                    sourceSets = listOf("main"),
                    directory = "src",
                    sourcePolicy = CliSourcePolicy.PRODUCTION_ONLY,
                    generatedSources = CliGeneratedSources.EXCLUDE,
                ),
            )
        val cases =
            listOf(
                firstAction(scoped) to
                    listOf("query", "--ref", "exact:v5:T", "--relation", "references", "--output", "occurrences") +
                        listOf("--relation-in", "src", "--relation-source-set", "main") +
                        listOf("--relation-sources=production", "--relation-generated=exclude", "--retain") +
                        budget,
                rowsAction(result, QueryResultCursor.parse(3).fixtureValue()) to
                    listOf("result", "read", "--ref", result, "--cursor", "3", "--output", "occurrences") + budget,
                evidenceAction(result, rows = 2, position = 5) to
                    listOf("result", "read", "--ref", result, "--cursor", "2", "--evidence-cursor", "5") +
                        listOf("--output", "occurrences", "--max-returned-bytes", "16000000"),
                sourceAction("candidate:v5:20") to listOf("source", "read", "--ref", "candidate:v5:20"),
            )
        for ((action, argv) in cases) {
            val composed = flagJson.encodeToJsonElement(CliEnvelope.serializer(), CliEnvelope(action)).jsonObject
            assertEquals(lowered(argv), composed, argv.joinToString(" "))
        }
    }

    @Test
    fun `sites flags select the request and keep the relation scope`() {
        val parsed =
            parsePublicCliArguments(
                listOf("report", "sites", "--ref", "exact:v5:T", "--relation-in", "src") +
                    listOf("--accounted", "--list-callable-references", "--omit-line-text", "--workspace", "w")
            )
        val command = assertRefined(parsed) as PublicCliCommand.Sites
        assertEquals(PublicCliWorkspace.Selected("w"), command.workspace)
        assertEquals(
            SitesRequest(
                "exact:v5:T",
                CliSourceDomain(null, "src", CliSourcePolicy.PRODUCTION_AND_TEST, CliGeneratedSources.INCLUDE),
                SitesCallableReferences.LISTED,
                SitesAccounting.REPORTED,
                SitesLineText.OMITTED,
            ),
            command.request,
        )
        val plain = assertRefined(parsePublicCliArguments(listOf("report", "sites", "--ref", "exact:v5:T")))
        assertEquals(
            PublicCliCommand.Sites(PublicCliWorkspace.Current, plainRequest),
            plain,
        )
    }

    @Test
    fun `sites rejects a missing reference and every flag outside its scope`() {
        val cases =
            mapOf(
                listOf("report", "sites") to
                    PublicCliArgumentFailure.Flag(PublicCliFlag.REF, PublicCliFlagProblem.MISSING_VALUE),
                listOf("report", "sites", "--ref", "exact:v5:T", "--output", "symbols") to
                    PublicCliArgumentFailure.Flag(PublicCliFlag.OUTPUT, PublicCliFlagProblem.IRRELEVANT_OPTION),
                listOf("report", "sites", "--ref", "exact:v5:T", "--relation", "callers") to
                    PublicCliArgumentFailure.Flag(PublicCliFlag.RELATION, PublicCliFlagProblem.IRRELEVANT_OPTION),
                listOf("report", "sites", "--ref", "exact:v5:A", "--ref", "exact:v5:B") to
                    PublicCliArgumentFailure.Flag(PublicCliFlag.REF, PublicCliFlagProblem.DUPLICATE_OPTION),
                listOf("query", "--ref", "exact:v5:T", "--accounted") to
                    PublicCliArgumentFailure.Flag(PublicCliFlag.ACCOUNTED, PublicCliFlagProblem.IRRELEVANT_OPTION),
            )
        for ((argv, failure) in cases) assertEquals(
            Refinement.Rejected(failure),
            parsePublicCliArguments(argv),
            "$argv",
        )
    }

    @Test
    fun `a refusal names its reason first and exits with the status of its reason`() {
        val refused = presentSites(SitesStop.Refused(SitesRefusalReason.LINE_UNAVAILABLE))
        val expected = checkNotNull(javaClass.getResource("/sites/refusal.expected.json")).readText()
        assertEquals(Json.encodeToString(Json.parseToJsonElement(expected)), refused.text)
        assertEquals(PublicShellExit.PROTOCOL, refused.exit)
        assertEquals(PublicShellExit.IO, SitesRefusalReason.SOURCE_LINE_UNREADABLE.exit)
    }

    private val plainRequest = SitesRequest("exact:v5:T", domain = null)

    private fun lowered(argv: List<String>): JsonObject {
        val lexed = assertRefined(lexPublicCliArguments(argv))
        val command = PublicCliCommandId.entries.single { it.argv == lexed.words }
        return assertRefined(lowerFlags(command, lexed))
    }

    private fun <T> assertRefined(refinement: Refinement<T, *>): T =
        when (refinement) {
            is Refinement.Refined -> refinement.value
            is Refinement.Rejected -> error("Rejected: ${refinement.failure}")
        }
}
