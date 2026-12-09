package io.github.amichne.kast.relation.contract

import io.github.amichne.kast.kernel.ElapsedTimeLimitMillis
import io.github.amichne.kast.kernel.Refinement
import io.github.amichne.kast.kernel.ResourceBudget
import io.github.amichne.kast.kernel.ResultLimit
import io.github.amichne.kast.kernel.WorkUnitLimit
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNotEquals
import org.junit.jupiter.api.Test

/** Only a callers fact examines invocations, and its producer evidence says what the examination found. */
class RelationProducerTest {
    private val fixture = CallbackInvocationFlowFixture()
    private val seed = RelationProducer.Seedable(fixture.range(15, 85), constructor = null)
    private val unseedable = RelationProducer.Unseedable(RelationProducerUnseedable.JAVA_CALL_SITE)

    @Test
    fun `a callers fact keeps whether its occurrence invokes the subject and why it has no seed`() {
        for (producer in listOf(RelationProducer.Unassessed, RelationProducer.NotInvocation, seed, unseedable)) {
            assertEquals(producer, fact(RelationMeaning.Callers, producer).value().producer)
        }
        assertNotEquals(
            fact(RelationMeaning.Callers, RelationProducer.NotInvocation).value().canonicalProjection(),
            fact(RelationMeaning.Callers, unseedable).value().canonicalProjection(),
        )
    }

    @Test
    fun `invocation evidence outside a callers fact or a seed outside its occurrence is rejected`() {
        for (producer in listOf(RelationProducer.NotInvocation, seed, unseedable)) {
            assertEquals(
                RelationFactFailure.INVOCATION_SCOPE_MISMATCH,
                fact(RelationMeaning.References, producer).failure(),
            )
        }
        val outside = RelationProducer.Seedable(fixture.range(25, 85), constructor = null)
        assertEquals(RelationFactFailure.INVOCATION_SCOPE_MISMATCH, fact(RelationMeaning.Callers, outside).failure())
    }

    private fun fact(
        meaning: RelationMeaning,
        producer: RelationProducer,
    ): Refinement<RelationFact, RelationFactFailure> =
        RelationFact.create(
            RelationRequest.start(fixture.target, meaning, budget),
            fixture.caller,
            fixture.target,
            fixture.occurrence(20, 80),
            RelationProvenance.K2_AUTHORED_SOURCE,
            producer,
        )

    private val budget =
        RelationBudget(
            ResourceBudget(
                ResultLimit.parse(8).value(),
                WorkUnitLimit.parse(32).value(),
                ElapsedTimeLimitMillis.parse(1000).value(),
            ),
            RelationByteLimit.parse(100000).value(),
        )
}

private fun <V, F> Refinement<V, F>.value(): V =
    when (this) {
        is Refinement.Refined -> value
        is Refinement.Rejected -> error(failure.toString())
    }

private fun <V, F> Refinement<V, F>.failure(): F =
    when (this) {
        is Refinement.Refined -> error("Expected rejection")
        is Refinement.Rejected -> failure
    }
