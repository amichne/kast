package io.github.amichne.kast.kernel

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test

class ValidationTest {
    @Test
    fun `map preserves an already proven failure set`() {
        val rejected = Validation.rejected<Int, Failure>(Failure.First)

        val result = rejected.map(Int::toString)

        assertEquals(rejected, result)
    }

    private fun <Strong, Failure> Validation<Strong, Failure>.rejectedFailures(): List<Failure> =
        when (this) {
            is Validation.Validated -> throw AssertionError("Expected rejection, received $this")
            is Validation.Rejected -> failures.toList()
        }

    private enum class Failure {
        First,
        Second,
        Blank,
        MissingKastPrefix,
    }
}
