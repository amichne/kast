package io.github.amichne.kast.protocol.contract

import io.github.amichne.kast.kernel.Refinement
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test

class LaunchPlatformAdmissionTest {
    @Test
    fun `only the launch line admits an IDE for a Host`() {
        assertEquals(Refinement.Refined(LaunchPlatformLine.IDEA_263), launchPlatformLine("263"))
        // A recorded older line stays readable to the installer, but no Host launches in it.
        for (raw in listOf("262", "264", "263.8311.190", "", "IDEA_263")) {
            assertEquals(Refinement.Rejected(IdeReleaseLineFailure.UNSUPPORTED), launchPlatformLine(raw), raw)
        }
    }
}
