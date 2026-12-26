package io.github.amichne.kast.runtime.hosted

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test

class ChangedObservationGateTest {
    @Test
    fun `the first observation is recorded with no repeats before it`() {
        assertEquals(0L, ChangedObservationGate<String>().admit("PENDING"))
    }

    @Test
    fun `repeats are withheld and the next change carries their count`() {
        val gate = ChangedObservationGate<String>()
        val _ = gate.admit("PENDING")

        val repeats = (1..9).map { gate.admit("PENDING") }

        assertEquals(List<Long?>(9) { null }, repeats)
        assertEquals(9L, gate.admit("COMPLETE"))
    }

    @Test
    fun `a return to an earlier state is a new transition`() {
        val gate = ChangedObservationGate<String>()
        val _ = gate.admit("PENDING")
        val _ = gate.admit("COMPLETE")

        assertEquals(0L, gate.admit("PENDING"))
    }
}
