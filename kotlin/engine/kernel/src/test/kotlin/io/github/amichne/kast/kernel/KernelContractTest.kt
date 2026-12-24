package io.github.amichne.kast.kernel

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test

class KernelContractTest {
    @Test
    fun `boundary primitives refine into closed kernel proof types`() {
        val operation = OperationId.parse("query.run").refinedValue()
        val capability = CapabilityId.parse("symbol.read").refinedValue()
        val budget =
            ResourceBudget(
                resultLimit = ResultLimit.parse(250).refinedValue(),
                workUnitLimit = WorkUnitLimit.parse(10_000).refinedValue(),
                elapsedTimeLimit = ElapsedTimeLimitMillis.parse(5_000).refinedValue(),
            )
        assertEquals("query.run", operation.value)
        assertEquals("symbol.read", capability.value)
        assertEquals(250, budget.resultLimit.value)
        assertEquals(10_000, budget.workUnitLimit.value)
        assertEquals(5_000, budget.elapsedTimeLimit.value)
    }

    @Test
    fun `invalid boundary primitives return finite typed failures`() {
        assertEquals(
            PermanentIdentityFailure.INVALID_FORMAT,
            OperationId.parse("symbol/discover").rejectedFailure(),
        )
        assertEquals(
            PermanentIdentityFailure.INVALID_FORMAT,
            CapabilityId.parse("Symbol.Read").rejectedFailure(),
        )
        assertEquals(PositiveLimitFailure.NOT_POSITIVE, ResultLimit.parse(0).rejectedFailure())
        assertEquals(PositiveLimitFailure.NOT_POSITIVE, WorkUnitLimit.parse(0).rejectedFailure())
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
