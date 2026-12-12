package io.github.amichne.kast.distribution.contract

import io.github.amichne.kast.kernel.Refinement
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test

class RecordedPlatformBuildTest {
    @Test
    fun `every recorded line admits its builds and keeps the line`() {
        for ((build, line) in
            listOf(
                "262.10315.125" to RecordedPlatformLine.IDEA_262,
                "262.9437.186" to RecordedPlatformLine.IDEA_262,
                "263.8311.190" to RecordedPlatformLine.IDEA_263,
                "263.1" to RecordedPlatformLine.IDEA_263,
            )) {
            assertEquals(Refinement.Refined(line), recordedPlatformLine(build), build)
        }
    }

    @Test
    fun `malformed builds and unrecorded lines reject with distinct failures`() {
        for (build in listOf("262", "262.", "263.*", "263/../1", "", "263.1-IJ")) {
            assertEquals(Refinement.Rejected(PlatformBuildFailure.MALFORMED_BUILD), recordedPlatformLine(build), build)
        }
        for (build in listOf("261.22158.277", "264.1", "2633.1", "26.1")) {
            assertEquals(Refinement.Rejected(PlatformBuildFailure.UNRECORDED_LINE), recordedPlatformLine(build), build)
        }
    }
}
