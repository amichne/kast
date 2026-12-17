package io.github.amichne.kast.cli.publicshell

import io.github.amichne.kast.appserver.query.PublicToolCanonical
import io.github.amichne.kast.kernel.Refinement
import io.github.amichne.kast.protocol.contract.QueryFromDocument
import io.github.amichne.kast.protocol.contract.QueryImpactFlowDocument
import io.github.amichne.kast.protocol.contract.QueryRunRequest
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

/**
 * An impact run from flags carries the issued seed and the declared effect set selection as typed documents, never as
 * text.
 */
class PublicCliImpactFlagsTest {
    /** The one seed of the expected run, so the flag value and the expected shape cannot drift apart. */
    private val seed =
        expected()
            .jsonObject
            .getValue("request")
            .jsonObject
            .getValue("source")
            .jsonObject
            .getValue("seeds")
            .jsonArray
            .single()
            .toString()

    @Test
    fun `an issued seed with flow, output, retention, declared effects and budget lowers to the expected run`() {
        val lowered =
            arguments(
                query(
                    "query",
                    "--impact-seed",
                    seed,
                    "--flow",
                    "kotlin-java-forward-v2",
                    "--output",
                    "value-paths",
                    "--retain",
                    "--declared-effects=acme-steps,acme-mocking",
                    "--max-returned-bytes",
                    "4096",
                )
            )
        val expected = expected()
        assertEquals(expected, lowered)
        assertEquals(canonical(expected), canonical(lowered))
    }

    @Test
    fun `without --flow the contract default flow applies`() {
        val run = canonical(arguments(query("query", "--impact-seed", seed, "--output", "value-paths", "--retain")))
        val impact = (run.from as QueryFromDocument.Impact).investigation
        assertEquals(QueryImpactFlowDocument.KOTLIN_FORWARD_V1, impact.flow)
        assertEquals(listOf(CALLABLE), impact.seeds.values.map { it.callable.value })
    }

    @Test
    fun `a malformed seed, an unknown flow or a mixed source rejects before admission`() {
        listOf(
                listOf("query", "--impact-seed", seed, "--flow", "KOTLIN_FORWARD_V1"),
                listOf("query", "--impact-seed", seed, "--flow", "java"),
                listOf("query", "--impact-seed", seed, "--name", "target"),
                listOf("query", "--impact-seed", seed, "--in", "src"),
                listOf("query", "--impact-seed", seed, "--impact-seed", seed),
                listOf("query", "--impact-seed", seed, "--output", "value-paths", "--fields", "name"),
                listOf("query", "--impact-seed", seed, "--terminal", "trace", "--output", "value-paths"),
                listOf("query", "--name", "target", "--flow", "kotlin-forward-v1"),
            )
            .forEach { assertTrue(parsePublicCliArguments(it) is Refinement.Rejected, it.toString()) }
    }

    @Test
    fun `a seed that does not decode as one producer rejects before admission`() {
        val invalid = Json.parseToJsonElement(resource("/recipe/impact-seed.invalid.json")).jsonArray
        assertEquals(5, invalid.size)
        for (malformed in invalid.map { if (it is JsonPrimitive) it.content else it.toString() }) {
            val argv = listOf("query", "--impact-seed", malformed, "--output", "value-paths")
            assertEquals(
                Refinement.Rejected(PublicCliArgumentFailure.INVALID_VALUE),
                parsePublicCliArguments(argv),
                malformed,
            )
        }
    }

    private fun expected(): JsonElement = Json.parseToJsonElement(resource("/recipe/impact-run.expected.json"))

    private fun resource(name: String) = checkNotNull(javaClass.getResource(name)).readText()

    private fun canonical(input: JsonElement): QueryRunRequest.Run {
        val admitted = admission(input)
        assertTrue(admitted is Refinement.Refined, "impact run must admit: $admitted")
        val canonical = (admitted as Refinement.Refined).value.canonical
        return (canonical as PublicToolCanonical.Query).request as QueryRunRequest.Run
    }

    private companion object {
        const val CALLABLE = "exact:v5:AAAAAAAAAAAAAAAAAAAAAQ"
    }
}
