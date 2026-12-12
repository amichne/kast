package io.github.amichne.kast.kernel

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test

class KernelPrimitivesTest {
    @Test
    fun `permanent identities refine canonical raw values`() {
        val operation = OperationId.parse("query.run")
        val capability = CapabilityId.parse("symbol.read")

        assertEquals("query.run", operation.refinedValue().value)
        assertEquals("symbol.read", capability.refinedValue().value)
        assertEquals(
            PermanentIdentityFailure.BLANK,
            OperationId.parse("  ").rejectedFailure(),
        )
        assertEquals(
            PermanentIdentityFailure.INVALID_FORMAT,
            CapabilityId.parse("Symbol Read").rejectedFailure(),
        )
    }

    @Test
    fun `resource budget excludes non-positive and unbounded limits`() {
        val resultLimit = ResultLimit.parse(250).refinedValue()
        val workUnitLimit = WorkUnitLimit.parse(10_000).refinedValue()
        val elapsedTimeLimit = ElapsedTimeLimitMillis.parse(5_000).refinedValue()

        assertEquals(
            ResourceBudget(resultLimit, workUnitLimit, elapsedTimeLimit),
            ResourceBudget(
                resultLimit = resultLimit,
                workUnitLimit = workUnitLimit,
                elapsedTimeLimit = elapsedTimeLimit,
            ),
        )
        assertEquals(
            PositiveLimitFailure.NOT_POSITIVE,
            ResultLimit.parse(0).rejectedFailure(),
        )
        assertEquals(
            PositiveLimitFailure.NOT_POSITIVE,
            WorkUnitLimit.parse(-1).rejectedFailure(),
        )
        assertEquals(
            PositiveLimitFailure.NOT_POSITIVE,
            ElapsedTimeLimitMillis.parse(0).rejectedFailure(),
        )
    }

    private fun <Strong, Failure> Refinement<Strong, Failure>.refinedValue(): Strong =
        when (this) {
            is Refinement.Refined -> value
            is Refinement.Rejected -> error("Expected refined value, got $failure")
        }

    private fun <Strong, Failure> Refinement<Strong, Failure>.rejectedFailure(): Failure =
        when (this) {
            is Refinement.Refined -> error("Expected rejection, got $value")
            is Refinement.Rejected -> failure
        }
}
