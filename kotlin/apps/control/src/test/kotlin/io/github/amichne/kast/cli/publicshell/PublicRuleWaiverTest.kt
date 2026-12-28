package io.github.amichne.kast.cli.publicshell

import io.github.amichne.kast.cli.rpc.SitesReplyFixtures
import io.github.amichne.kast.kernel.Refinement
import io.github.amichne.kast.protocol.contract.RuleWaiverTerms
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Test

/** A waiver accepts calls like an entry does, but for a person and until a date. */
internal class PublicRuleWaiverTest : RuleBaselineCase() {
    private val terms = RuleWaiverTerms("team-orders", "The new writer has no batch call yet.", "2027-03-31")

    @Test
    fun `a waiver accepts its calls until the end of its last day and the report names them`() {
        for (today in listOf(TODAY, LAST_DAY)) {
            val report = check(accepted(WAIVED, today), page(*old), ONCE, TWICE)

            assertEquals(RuleResult.PROVEN_ABSENT, report.result)
            assertEquals(1 to 1, report.baseline?.let { it.entries to it.acceptedCalls })
            val waived = checkNotNull(report.baseline?.waived)
            assertEquals(1 to "$today", waived.waivers to waived.checkedOn)
            assertEquals(listOf(3, 4), waived.calls.map { it.site.line })
            assertEquals(setOf(terms), waived.calls.map { it.waiver }.toSet())
        }
    }

    @Test
    fun `the waived calls have the order of the source`() {
        val report = check(accepted(WAIVED), page(old[2], old[1], old[0]), TWICE, ONCE)

        assertEquals(listOf(3, 4), report.baseline?.waived?.calls?.map { it.site.line })
    }

    @Test
    fun `each call of an expired waiver is a violation and the report names the owner`() {
        val report = check(accepted(WAIVED, LAST_DAY.plusDays(1)), page(*old), ONCE, TWICE)

        assertEquals(RuleResult.VIOLATED, report.result)
        assertEquals(listOf(3, 4), report.violations.map { it.line })
        assertEquals(emptyList<RuleWaivedCall>(), report.baseline?.waived?.calls)
        assertEquals(
            listOf(TWICE.difference(RuleBaselineState.EXPIRED, calls = 2, found = 2).copy(waiver = terms)),
            report.baseline?.differences,
        )
    }

    @Test
    fun `a waiver accepts neither one more call nor a call that is gone`() {
        val more = check(accepted(WAIVED), page(*old, call("save(\"4\")", TWICE)), ONCE, TWICE)
        assertEquals(listOf(3, 4, 5), more.violations.map { it.line })
        assertEquals(listOf(RuleBaselineState.EXCEEDED), more.baseline?.differences?.map { it.state })

        for (today in listOf(TODAY, LAST_DAY.plusDays(1))) {
            val gone = check(accepted(WAIVED, today), page(old[0]), ONCE)
            assertEquals(RuleResult.VIOLATED, gone.result)
            assertEquals(listOf(RuleBaselineState.STALE), gone.baseline?.differences?.map { it.state })
        }
    }

    @Test
    fun `an expired waiver violates the rule on a partial read`() {
        val report =
            check(accepted(WAIVED, LAST_DAY.plusDays(1)), SitesReplyFixtures.partialAnswer(old[0], old[1]), ONCE, TWICE)
        assertEquals(RuleResult.VIOLATED, report.result)
        assertEquals(listOf(3), report.violations.map { it.line })
    }

    @Test
    fun `the published schemas admit a baseline with a waiver and both reports about it`() {
        assertPublished("rule.baseline", WAIVED)
        for ((today, status) in listOf(TODAY to 0, LAST_DAY.plusDays(1) to 12)) {
            val shown = presentRuleCheck(Refinement.Refined(check(accepted(WAIVED, today), page(*old), ONCE, TWICE)))
            assertEquals(status, shown.exit.code)
            assertPublished("rule.check", shown.text)
        }
    }

    @Test
    fun `a baseline without waivers gives a report without a date`() {
        assertNull(check(page(*old), ONCE, TWICE).baseline?.waived)
    }

    @Test
    fun `a waiver without an owner, a reason or a date is refused`() {
        val first = RuleBaselineLocation.waiver(0)
        val cases =
            listOf(
                WAIVED.replace("team-orders", " ") to
                    RuleBaselineFailure.InvalidWaiver(first, RuleWaiverProblem.OWNER_BLANK),
                WAIVED.replace(terms.reason, "") to
                    RuleBaselineFailure.InvalidWaiver(first, RuleWaiverProblem.REASON_BLANK),
                WAIVED.replace("2027-03-31", "2027-02-30") to
                    RuleBaselineFailure.InvalidWaiver(first, RuleWaiverProblem.EXPIRES_NOT_A_DATE),
                WAIVED.replace("2027-03-31", "+12027-03-31") to
                    RuleBaselineFailure.InvalidWaiver(first, RuleWaiverProblem.EXPIRES_NOT_A_DATE),
                WAIVED.replace("\"calls\": 2", "\"calls\": 0") to RuleBaselineFailure.InvalidCount(first),
                WAIVED.replace("app.once", "app.twice") to RuleBaselineFailure.RepeatedKey(first),
                WAIVED.replace("\"owner\"", "\"who\"") to RuleBaselineFailure.Malformed,
            )
        for ((content, expected) in cases) {
            val admitted = RuleBaseline.admit(Json.parseToJsonElement(content).jsonObject, rule)
            assertEquals(Refinement.Rejected(expected), admitted)
        }
    }

    private companion object {
        val WAIVED = RuleFixtures.text("rule-baseline", "waived")
    }
}
