package io.github.amichne.kast.protocol.contract

import kotlinx.serialization.SerializationException
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.assertThrows

class ImpactPathPositionDecodingTest {
    private val fixture = ImpactPeerFixture()
    private val encoded = Json.encodeToJsonElement(ImpactPathDocument.serializer(), fixture.path).jsonObject

    @Test
    fun `a path decodes with one position for each distinct site it names`() {
        assertEquals(fixture.path, Json.decodeFromJsonElement(ImpactPathDocument.serializer(), encoded))
    }

    @Test
    fun `a path without the producer position is rejected`() {
        val positions = encoded.getValue("positions").jsonArray
        assertThrows<SerializationException> { decode(JsonArray(positions.drop(1))) }
    }

    @Test
    fun `a path that positions one site twice is rejected`() {
        val positions = encoded.getValue("positions").jsonArray
        assertThrows<SerializationException> { decode(JsonArray(positions + positions.first())) }
    }

    private fun decode(positions: JsonArray): ImpactPathDocument =
        Json.decodeFromJsonElement(ImpactPathDocument.serializer(), JsonObject(encoded + ("positions" to positions)))
}
