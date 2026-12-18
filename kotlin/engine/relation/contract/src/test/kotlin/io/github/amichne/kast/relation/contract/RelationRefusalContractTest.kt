package io.github.amichne.kast.relation.contract

import io.github.amichne.kast.kernel.ElapsedTimeLimitMillis
import io.github.amichne.kast.kernel.Refinement
import io.github.amichne.kast.kernel.ResourceBudget
import io.github.amichne.kast.kernel.ResultLimit
import io.github.amichne.kast.kernel.WorkUnitLimit
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertInstanceOf
import org.junit.jupiter.api.Test

/** Only a complete-only request without a row and with a known gap can refuse before its read. */
class RelationRefusalContractTest {
    private val case = CallbackInvocationFlowFixture()
    private val gap = setOf(RelationLimitation.PROVIDER_INCOMPLETE)

    @Test
    fun `a complete-only request with a known gap refuses with no known minimum`() {
        val refused = RelationCompilation.qualifiedRefused(batch(RelationAcceptedCompleteness.COMPLETE), gap)
        val coverage = assertInstanceOf(Refinement.Refined::class.java, refused).value as RelationCompilation.Qualified
        val refusal = assertInstanceOf(RelationIncompleteCoverage.Refused::class.java, coverage.coverage)
        assertEquals(gap, refusal.limitations)
        assertEquals(0, refusal.knownMinimum.value)
    }

    @Test
    fun `a refusal needs a complete-only request, a known gap and no row`() {
        assertEquals(
            Refinement.Rejected(RelationIncompleteCoverageFailure.PARTIAL_ACCEPTED),
            RelationCompilation.qualifiedRefused(batch(RelationAcceptedCompleteness.PARTIAL), gap),
        )
        assertEquals(
            Refinement.Rejected(RelationIncompleteCoverageFailure.EMPTY_LIMITATIONS),
            RelationCompilation.qualifiedRefused(batch(RelationAcceptedCompleteness.COMPLETE), emptySet()),
        )
        assertEquals(
            Refinement.Rejected(RelationIncompleteCoverageFailure.ROWS_READ),
            RelationCompilation.qualifiedRefused(batch(RelationAcceptedCompleteness.COMPLETE, withRow = true), gap),
        )
    }

    @Test
    fun `a request accepts a partial answer unless it asks for a complete one`() {
        assertEquals(RelationAcceptedCompleteness.PARTIAL, request().acceptedCompleteness)
        val complete = request().accepting(RelationAcceptedCompleteness.COMPLETE)
        assertEquals(RelationAcceptedCompleteness.COMPLETE, complete.acceptedCompleteness)
        val partial = complete.accepting(RelationAcceptedCompleteness.PARTIAL)
        assertEquals(RelationAcceptedCompleteness.PARTIAL, partial.acceptedCompleteness)
        assertEquals(complete.scopeFingerprint, partial.scopeFingerprint)
        assertEquals(complete.providerCursor, partial.providerCursor)
    }

    private fun batch(accepted: RelationAcceptedCompleteness, withRow: Boolean = false): RelationBatch {
        val request = request().accepting(accepted)
        val facts =
            if (withRow)
                listOf(
                    RelationFact.create(
                            request,
                            request.subject,
                            case.target,
                            case.occurrence(35, 36),
                            RelationProvenance.K2_AUTHORED_SOURCE,
                        )
                        .value()
                )
            else emptyList()
        return RelationBatch.create(
                request,
                facts,
                RelationByteCount.parse(facts.sumOf { it.canonicalProjection().utf8Size() }).value(),
                RelationWorkCount.parse(facts.size.toLong()).value(),
                RelationResultCount.parse(facts.size).value(),
            )
            .value()
    }

    private fun request(): RelationRequest =
        RelationRequest.start(
            case.caller,
            RelationMeaning.Callees,
            RelationBudget(
                ResourceBudget(
                    ResultLimit.parse(4).value(),
                    WorkUnitLimit.parse(4L).value(),
                    ElapsedTimeLimitMillis.parse(1000L).value(),
                ),
                RelationByteLimit.parse(100_000L).value(),
            ),
        )
}

private fun <V, F> Refinement<V, F>.value(): V =
    when (this) {
        is Refinement.Refined -> value
        is Refinement.Rejected -> error("Invalid fixture: $failure")
    }
