package io.github.amichne.kast.evidence.sqlite

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test

class MutationRecoveryOwnershipTest {
    private val process = MutationRecoveryOwnership.Process
    private val current = process.current

    @Test
    fun `a stored holder reads back exactly and a foreign spelling is malformed`() {
        val held = MutationRecoveryOwner(42, ProcessStart.Known(1_700_000_000_000))
        assertEquals(StoredReservationHolder.Held(held), MutationRecoveryOwner.parse(held.spelling))
        val unknown = MutationRecoveryOwner(42, ProcessStart.Unknown)
        assertEquals(StoredReservationHolder.Held(unknown), MutationRecoveryOwner.parse(unknown.spelling))
        listOf("", "pid:42", "pid:-1:5", "pid:42:5:6", "host:42:5").forEach {
            assertEquals(StoredReservationHolder.Malformed, MutationRecoveryOwner.parse(it), it)
        }
    }

    @Test
    fun `only a holder proven gone can be taken over`() {
        assertEquals(ReservationStanding.CURRENT, process.standing(current))
        assertEquals(ReservationStanding.LIVE, process.standing(current.copy(start = ProcessStart.Unknown)))
        assertEquals(
            ReservationStanding.GONE,
            process.standing(MutationRecoveryOwner(NO_PROCESS, ProcessStart.Unknown)),
        )
        when (val start = current.start) {
            is ProcessStart.Known ->
                assertEquals(
                    ReservationStanding.GONE,
                    process.standing(current.copy(start = ProcessStart.Known(start.epochMillis + 1))),
                )
            ProcessStart.Unknown ->
                assertEquals(ReservationStanding.LIVE, process.standing(current.copy(start = ProcessStart.Known(1))))
        }
    }

    private companion object {
        /** Above every pid limit an operating system configures. */
        const val NO_PROCESS = 999_999_999_999_999_999L
    }
}
