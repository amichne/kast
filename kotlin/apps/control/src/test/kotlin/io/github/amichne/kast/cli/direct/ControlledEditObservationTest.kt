package io.github.amichne.kast.cli.direct

import kotlinx.coroutines.CancellationException
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertSame
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.assertThrows

class ControlledEditObservationTest {
    @Test
    fun `subprocess phase evidence retains failures without swallowing or replaying effects`() {
        for (failure in listOf(null, CancellationException("cancelled"), IllegalStateException("failed"))) {
            val events = mutableListOf<ControlledEditObservation>()
            var calls = 0
            var now = 0L
            val effect = {
                observeControlledEdit(ControlledEditPhase.APPLY, { now }, events::add) {
                    calls++
                    now = 10L
                    if (failure != null) throw failure
                    42
                }
            }
            if (failure == null) assertEquals(42, effect())
            else
                assertSame(
                    failure,
                    assertThrows<RuntimeException> {
                        val _ = effect()
                    },
                )
            assertEquals(1, calls)
            assertEquals(ControlledEditOutcome.STARTED, events.first().outcome)
            assertEquals(10L, events.last().elapsedNanos)
            assertEquals(
                when (failure) {
                    null -> ControlledEditOutcome.RETURNED
                    is CancellationException -> ControlledEditOutcome.CANCELLED
                    else -> ControlledEditOutcome.FAILED
                },
                events.last().outcome,
            )
        }
    }
}
