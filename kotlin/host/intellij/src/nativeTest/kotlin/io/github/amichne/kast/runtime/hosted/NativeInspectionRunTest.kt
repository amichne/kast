package io.github.amichne.kast.runtime.hosted

import io.github.amichne.kast.diagnostic.intellij.inspection.InspectionProfileSelection
import io.github.amichne.kast.kernel.Refinement
import io.github.amichne.kast.protocol.contract.InspectionFileGapReason
import io.github.amichne.kast.protocol.contract.InspectionProfileProblem
import io.github.amichne.kast.protocol.contract.SkippedInspectionReason
import kotlinx.coroutines.runBlocking

private const val REDUNDANT = "package app\n\nclass Empty()\n\nfun work(): Unit {\n    println()\n}\n"

class NativeInspectionRunTest : NativeInspectionFixtureTest() {
    fun testAReviewListsBothRulesAndKeepsTheFile() = runBlocking {
        val path = source(REDUNDANT)
        val report =
            inspect(listOf(path), profileOf("RemoveEmptyPrimaryConstructor", "RedundantUnitReturnType")).report()
        assertEquals(
            listOf("RemoveEmptyPrimaryConstructor:AVAILABLE", "RedundantUnitReturnType:AVAILABLE"),
            report.cleanups(),
        )
        assertEquals("3,5", report.findings.values.joinToString(",") { "${it.problem.site.line}" })
        assertTrue(report.gaps.toString(), report.gaps.isEmpty())
        assertEquals(REDUNDANT, path.text())
    }

    fun testARuleThatIsOffOrSuppressedReportsNothing() = runBlocking {
        val suppressed = REDUNDANT.replace("fun work", "@Suppress(\"RedundantUnitReturnType\")\nfun work")
        val path = source(suppressed)
        assertEquals(emptyList<String>(), inspect(listOf(path), profileOf("RedundantUnitReturnType")).report().rules())
        val off =
            profileOf("RedundantUnitReturnType")
                .replace(
                    "</profile>",
                    "<inspection_tool class=\"RemoveEmptyPrimaryConstructor\" enabled=\"false\" " +
                        "level=\"WARNING\" /></profile>",
                )
        assertEquals(emptyList<String>(), inspect(listOf(path), off).report().rules())
    }

    fun testAnUnknownRuleIsAGap() = runBlocking {
        val path = source(REDUNDANT)
        val report = inspect(listOf(path), profileOf("RedundantUnitReturnType", "TeamRuleOfAnotherPlugin")).report()
        assertEquals(listOf("RedundantUnitReturnType"), report.rules())
        assertEquals(
            listOf("TeamRuleOfAnotherPlugin" to SkippedInspectionReason.UNAVAILABLE),
            report.gaps.inspections.values.map { it.rule.value to it.reason },
        )
    }

    fun testAScopeThatTheProjectDoesNotDefineIsAGap() = runBlocking {
        val path = source(REDUNDANT)
        val scoped =
            profileOf(
                "RedundantUnitReturnType",
                inner = """<scope name="Team scope" level="WARNING" enabled="true" />""",
            )
        val report = inspect(listOf(path), scoped).report()
        assertEquals(emptyList<String>(), report.rules())
        assertEquals(
            listOf(SkippedInspectionReason.SCOPE_UNDEFINED),
            report.gaps.inspections.values.map { it.reason },
        )
    }

    fun testAFileWithACompilerErrorIsAGap() = runBlocking {
        val path = source(REDUNDANT + "\nval broken: Int = \"text\"\n")
        val report = inspect(listOf(path), profileOf("RedundantUnitReturnType")).report()
        assertEquals(listOf(InspectionFileGapReason.COMPILER_ERRORS), report.gaps.files.values.map { it.reason })
    }

    fun testTextThatIsNotAProfileIsRejected() {
        val _ = source(REDUNDANT)
        for ((text, problem) in
            listOf(
                "<profile" to InspectionProfileProblem.MALFORMED_XML,
                "<project />" to InspectionProfileProblem.NOT_A_PROFILE,
                profileOf() to InspectionProfileProblem.NOTHING_ENABLED,
            )) {
            assertEquals(Refinement.Rejected(problem), InspectionProfileSelection.admit(packetQueryText(text), project))
        }
    }
}
