package io.github.amichne.kast.cli.publicshell

import io.github.amichne.kast.kernel.Refinement
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class PublicCliPredicateTest {
    @Test
    fun `each filter flag gives one admitted stage in argv order`() {
        val cases = Json.decodeFromString<List<FilterFlagCase>>(resource("/public-replay/filter-flags.json"))
        val argv = listOf("query", "--all") + cases.flatMap { listOf(it.flag, it.value) }

        val lowered = arguments(query(*argv.toTypedArray()))

        val steps = lowered.getValue("request").jsonObject.getValue("steps").jsonArray
        assertEquals(cases.map { it.predicate }, steps.map { predicate(it.jsonObject) })
        assertTrue(admission(lowered) is Refinement.Refined, "filters must admit: ${admission(lowered)}")
    }

    @Test
    fun `a list flag rejects a repeated, unknown or empty spelling`() {
        for (value in listOf("suspend,suspend", "Suspend", "suspend,", "lateinit")) {
            val parsed = parsePublicCliArguments(listOf("query", "--all", "--modifier", value))
            assertEquals(PublicCliFlag.MODIFIER.invalidValue(), parsed, value)
        }
    }

    @Serializable private data class FilterFlagCase(val flag: String, val value: String, val predicate: JsonObject)

    private fun resource(name: String) = checkNotNull(javaClass.getResource(name)).readText()

    private fun predicate(step: JsonObject): JsonObject = step.getValue("predicate").jsonObject
}
