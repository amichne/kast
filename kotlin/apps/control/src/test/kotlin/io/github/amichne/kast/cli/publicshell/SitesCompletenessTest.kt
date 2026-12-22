package io.github.amichne.kast.cli.publicshell

import io.github.amichne.kast.protocol.contract.CompletenessGap
import io.github.amichne.kast.protocol.contract.QueryProofModelDocument
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test

class SitesCompletenessTest {
    private fun completeness(
        exhaustive: Boolean = true,
        failures: Int? = 0,
        omissions: Int? = 0,
        evidenceComplete: Boolean = true,
    ): SitesCompleteness =
        SitesCompleteness.of(
            exhaustive = exhaustive,
            failures = failures,
            omissions = omissions,
            total = 1,
            excludedCallbackCalls = 0,
            proofModel = QueryProofModelDocument(),
            evidenceComplete = evidenceComplete,
        )

    @Test
    fun `an answer with no gap is complete`() {
        val summary = completeness()

        assertEquals(CompletenessState.COMPLETE, summary.state)
        assertEquals(emptyList<CompletenessGap>(), summary.gaps)
    }

    @Test
    fun `each unproven fact is a gap of a partial answer, in a fixed order`() {
        val summary = completeness(exhaustive = false, failures = 2, omissions = 1, evidenceComplete = false)

        assertEquals(CompletenessState.PARTIAL, summary.state)
        assertEquals(
            listOf(
                CompletenessGap.NOT_EXHAUSTIVE,
                CompletenessGap.FAILURES,
                CompletenessGap.OMISSIONS,
                CompletenessGap.EVIDENCE_INCOMPLETE,
            ),
            summary.gaps,
        )
    }

    @Test
    fun `unknown failure and omission counts are gaps, not proof of none`() {
        val summary = completeness(failures = null, omissions = null)

        assertEquals(CompletenessState.PARTIAL, summary.state)
        assertEquals(listOf(CompletenessGap.FAILURES, CompletenessGap.OMISSIONS), summary.gaps)
    }

    @Test
    fun `a report names its gaps once and in declaration order, whatever order it collects them in`() {
        val completeness =
            ReportCompleteness.of(CompletenessGap.entries.reversed() + CompletenessGap.entries)

        assertEquals(CompletenessGap.entries.toList(), completeness.gaps)
    }
}
