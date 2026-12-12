package io.github.amichne.kast.change.verify

import io.github.amichne.kast.change.contract.LiveReplaceBodyChangePlan
import io.github.amichne.kast.change.contract.LiveReplaceBodyPlanCodec
import io.github.amichne.kast.kernel.Refinement
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNotEquals
import org.junit.jupiter.api.Assertions.assertSame
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.assertInstanceOf

class ReceiptReadbackTest {
    @Test
    fun `another execution of the same plan cannot confirm a new receipt`() {
        val expected = historicalReceiptFixture(local = true)
        val other = historicalReceiptFixture()
        assertEquals(expected.plan.planId, other.plan.planId)
        assertNotEquals(expected.identity, other.identity)
        val issued = LiveChangeReceiptIssuance.Issued(other)
        assertEquals(
            LiveChangeReceiptIssuance.Rejected(LiveChangeReceiptStoreFailure.IDENTITY_COLLISION),
            issued.confirm(expected.identity),
        )
        assertSame(issued, issued.confirm(other.identity))
    }

    @Test
    fun `readback requires the requested plan even for independently valid history`() {
        val receipt = historicalReceiptFixture()
        val found = LiveChangeReceiptLookup.Found(receipt)
        val other =
            LiveReplaceBodyPlanCodec.decode(
                checkNotNull(javaClass.getResource("/live-replace-body-plan-v1.json")).readText().trim()
            )
        assertEquals(
            LiveChangeReceiptLookup.Rejected(LiveChangeReceiptStoreFailure.IDENTITY_COLLISION),
            found.forPlan(assertInstanceOf<Refinement.Refined<LiveReplaceBodyChangePlan>>(other).value),
        )
        assertSame(found, found.forPlan(historicalReceiptFixture(local = true).plan))
    }

    @Test
    fun `missing history and existing storage failures keep their meaning`() {
        val expected = historicalReceiptFixture()
        val missing = LiveChangeReceiptLookup.Missing
        assertSame(missing, missing.forPlan(expected.plan))
        assertSame(LiveChangeReplay.Missing, missing.replay(expected.plan) { error("Missing receipt") })
        for (failure in LiveChangeReceiptStoreFailure.entries) {
            val refused = LiveChangeReceiptIssuance.Rejected(failure)
            val unreadable = LiveChangeReceiptLookup.Rejected(failure)
            assertSame(refused, refused.confirm(expected.identity))
            assertSame(unreadable, unreadable.forPlan(expected.plan))
            assertSame(LiveChangeReplay.Unconfirmed, unreadable.replay(expected.plan) { error("Not a receipt") })
        }
    }
}
