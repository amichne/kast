package io.github.amichne.kast.change.contract.replacement

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class ReplacementSettlementTest {
    private val source = "legacyFetch(a, null); legacyFetch(b, null)"
    private val first = fetchReplacement.eligible(source.legacyCall("legacyFetch(a, null)", "a"))
    private val second = fetchReplacement.eligible(source.legacyCall("legacyFetch(b, null)", "b"))

    @Test
    fun `a captured name gets its qualified spelling, the constructor first`() {
        val spellings = mutableListOf<ReplacementSpelling>()
        val settled = ReplacementCheck { attempts ->
            attempts.map { attempt ->
                spellings += attempt.spelling
                AttemptObservation.Names(binding(attempt.spelling.function), binding(attempt.spelling.constructors))
                    .verifiedWhenIntended()
            }
        }
            .settle(listOf(first))
        assertEquals(
            listOf(
                ReplacementSpelling(NameSpelling.SHORT, NameSpelling.SHORT),
                ReplacementSpelling(NameSpelling.SHORT, NameSpelling.QUALIFIED),
                ReplacementSpelling(NameSpelling.QUALIFIED, NameSpelling.QUALIFIED),
            ),
            spellings,
        )
        assertEquals(1, settled.verified.size)
        assertTrue(settled.failed.isEmpty())
    }

    @Test
    fun `a name that stays captured when qualified is a conflict, and an absent one is unresolved`() {
        for ((binding, detail) in
            listOf(
                NameBinding.OTHER to ResidueDetail.NAME_CAPTURED,
                NameBinding.UNRESOLVED to ResidueDetail.REPLACEMENT_UNRESOLVED,
            )) {
            val settled = ReplacementCheck { attempts ->
                attempts.map { AttemptObservation.Names(binding, NameBinding.INTENDED) }
            }
                .settle(listOf(first))
            assertEquals(listOf(FailedReplacement(first, detail)), settled.failed)
            assertTrue(settled.verified.isEmpty())
        }
    }

    @Test
    fun `a change that leaves starts another check of the changes that stay`() {
        val rounds = mutableListOf<Int>()
        val settled = ReplacementCheck { attempts ->
            rounds += attempts.size
            attempts.map { attempt ->
                if (attempt.call == second) AttemptObservation.Failed(ResidueDetail.RESULT_TYPE_DIFFERS)
                else AttemptObservation.Verified
            }
        }
            .settle(listOf(first, second))
        assertEquals(listOf(2, 1), rounds)
        assertEquals(listOf(first), settled.verified.map { it.call })
        assertEquals(listOf(FailedReplacement(second, ResidueDetail.RESULT_TYPE_DIFFERS)), settled.failed)
    }

    private fun binding(spelling: NameSpelling) =
        when (spelling) {
            NameSpelling.SHORT -> NameBinding.OTHER
            NameSpelling.QUALIFIED -> NameBinding.INTENDED
        }

    private fun AttemptObservation.Names.verifiedWhenIntended(): AttemptObservation =
        if (function == NameBinding.INTENDED && constructors == NameBinding.INTENDED) AttemptObservation.Verified
        else this
}
