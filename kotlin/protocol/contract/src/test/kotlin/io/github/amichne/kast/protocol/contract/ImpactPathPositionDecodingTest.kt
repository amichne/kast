package io.github.amichne.kast.protocol.contract

import kotlinx.serialization.SerializationException
import kotlinx.serialization.json.Json
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.assertThrows

class ImpactPathPositionDecodingTest {
    private val fixture = ImpactPeerFixture()
    private val positions = fixture.path.positions.values

    @Test
    fun `a path decodes with one position for each distinct site it names`() {
        assertEquals(fixture.path, roundTrip(fixture.path))
    }

    @Test
    fun `a path without the producer position is rejected`() {
        assertThrows<SerializationException> {
            val _ = roundTrip(withPositions(positions.drop(1)))
        }
    }

    @Test
    fun `a path that positions one site twice is rejected`() {
        assertThrows<SerializationException> {
            val _ = roundTrip(withPositions(positions + positions.first()))
        }
    }

    /** The constructor admits any positions, so the decoder is the boundary under test. */
    private fun withPositions(values: List<ImpactSitePositionDocument>) =
        fixture.path.copy(positions = fixture.values.bounded(values))

    private fun roundTrip(path: ImpactPathDocument): ImpactPathDocument =
        Json.decodeFromString(
            ImpactPathDocument.serializer(),
            Json.encodeToString(ImpactPathDocument.serializer(), path),
        )
}
