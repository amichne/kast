package io.github.amichne.kast.cli.rpc

import io.github.amichne.kast.appserver.query.PublicToolCanonical
import io.github.amichne.kast.appserver.query.PublicToolContract
import io.github.amichne.kast.cli.publicshell.PublicElapsedGrant
import io.github.amichne.kast.cli.publicshell.PublicShellExit
import io.github.amichne.kast.cli.publicshell.classifyPublicReply
import io.github.amichne.kast.protocol.contract.QueryOutputDocument
import io.github.amichne.kast.protocol.contract.QueryRunRequest
import io.github.amichne.kast.protocol.contract.QuerySymbolFieldDocument
import io.github.amichne.kast.protocol.registry.PublicToolIdentity
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonObject
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Test

class RecipePageFixturesTest {
    @Test
    fun `scripted replies match the CLI projection admitted by the installed query schema`() {
        assertResource("answers", RecipePageFixtures.serialized())
    }

    @Test
    fun `scripted read requests are admitted with the presentation of each returned page`() {
        val requests = assertResource("requests", RecipePageFixtures.requests())
        val replies = resource("answers")
        for ((name, input) in requests) {
            val admitted = PublicToolContract.admit(PublicToolIdentity.QUERY_SYMBOLS, input).fixtureValue()
            val read = (admitted.canonical as PublicToolCanonical.Query).request as QueryRunRequest.ReadResult
            assertReadPosition(name, read)
            for (page in pagesFor(name)) {
                val document = replies.getValue(page).jsonObject.getValue("document").jsonObject
                val question = document.getValue("question").jsonObject
                if (name == "occurrences") {
                    assertEquals(read.output, question.output("output"), page)
                    assertFalse("presentation_output" in document, page)
                } else {
                    assertEquals(symbols(QuerySymbolFieldDocument.NAME), question.output("output"), page)
                    assertEquals(read.output, document.output("presentation_output"), page)
                }
            }
        }
    }

    private fun assertReadPosition(name: String, read: QueryRunRequest.ReadResult) {
        assertEquals(recipeResult, read.result)
        assertEquals(if (name == "rowSuffix") 1 else 0, read.cursor.value)
        assertEquals(if (name == "evidenceSuffix") 1 else null, read.evidenceCursor?.value)
    }

    private fun pagesFor(name: String) =
        when (name) {
            "traversal" -> listOf("traversalFirst")
            "rowSuffix",
            "evidenceSuffix" -> listOf(name)
            "occurrences" ->
                listOf(
                    "occurrencesFirst",
                    "occurrencesLast",
                    "deliveryFirst",
                    "deliveryLast",
                    "timeoutFirst",
                    "timeoutLast",
                )
            else -> listOf("${name}First", "${name}Last")
        }

    @Test
    fun `scripted qualified and rejected replies preserve their public exit classes`() {
        for ((name, value) in resource("answers")) {
            val reply = Json.decodeFromJsonElement(ToolRpcReply.serializer(), value)
            val expected =
                when (name) {
                    "timeoutFirst",
                    "timeoutLast" -> PublicShellExit.ELAPSED
                    "deliveryFirst",
                    "deliveryLast" -> PublicShellExit.DELIVERY
                    "qualifiedOccurrence",
                    "qualifiedEvidence",
                    "rejected" -> PublicShellExit.SEMANTIC
                    // The managed workspace boundary is not a process boundary category, so it classifies fail-closed.
                    "boundaryRejected" -> PublicShellExit.PROTOCOL
                    "inputRejected" -> PublicShellExit.INPUT
                    else -> PublicShellExit.COMPLETE
                }
            assertEquals(expected, classifyPublicReply(reply, PublicElapsedGrant.EXPLICIT), name)
        }
    }

    private fun JsonObject.output(key: String) =
        Json.decodeFromJsonElement(QueryOutputDocument.serializer(), getValue(key))

    private fun assertResource(name: String, generated: String): JsonObject {
        val expected = resource(name)
        val actual = Json.parseToJsonElement(generated).jsonObject
        assertEquals(expected.keys, actual.keys, name)
        for ((key, value) in expected) assertEquals(value, actual.getValue(key), key)
        return expected
    }

    private fun resource(name: String) =
        Json.parseToJsonElement(checkNotNull(javaClass.getResource("/recipe/$name.json")).readText()).jsonObject
}
