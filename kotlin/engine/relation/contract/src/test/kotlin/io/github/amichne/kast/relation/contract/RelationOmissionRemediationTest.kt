package io.github.amichne.kast.relation.contract

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test

class RelationOmissionRemediationTest {
    @Test
    fun `an unresolved target asks for a diagnostic check because omission evidence holds no compiler diagnostic`() {
        val omission =
            RelationOmissionEvidence.unmeasured(
                RelationProviderKind.INTELLIJ_REFERENCES_V2,
                RelationLimitation.UNRESOLVED_TARGET,
            )

        assertEquals(RelationRemediation.CHECK_DIAGNOSTICS, omission.remediation)
    }
}
