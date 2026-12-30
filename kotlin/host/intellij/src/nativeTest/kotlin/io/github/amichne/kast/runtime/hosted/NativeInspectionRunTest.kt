package io.github.amichne.kast.runtime.hosted

import io.github.amichne.kast.diagnostic.intellij.inspection.InspectionProfileSelection
import io.github.amichne.kast.diagnostic.intellij.inspection.loadCommittedScopes
import io.github.amichne.kast.kernel.Refinement
import io.github.amichne.kast.protocol.contract.InspectionFileGapReason
import io.github.amichne.kast.protocol.contract.InspectionProfileProblem
import io.github.amichne.kast.protocol.contract.SkippedInspectionReason
import java.nio.file.Files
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

    fun testAScopeThatTheRepositorySharesProtectsItsFiles() = runBlocking {
        val paths = sources(mapOf("app/A.kt" to REDUNDANT, "app/B.kt" to REDUNDANT.replace("package app", "package b")))
        val root = getOrCreateProjectBaseDir().toNioPath()
        val scopes = Files.createDirectories(root.resolve(".idea/scopes"))
        fun share(pattern: String) {
            val scope = """<scope name="Team scope" pattern="$pattern" />"""
            val _ =
                Files.writeString(
                    scopes.resolve("Team_scope.xml"),
                    """<component name="DependencyValidationManager">$scope</component>""",
                )
            loadCommittedScopes(project, root)
        }
        val scoped =
            profileOf(
                "RedundantUnitReturnType",
                inner = """<scope name="Team scope" level="WARNING" enabled="false" />""",
            )
        share("file:*B.kt")
        val report = inspect(paths, scoped).report()
        assertTrue(report.gaps.toString(), report.gaps.isEmpty())
        assertEquals(listOf("A.kt"), report.findings.values.map { it.problem.site.file.value.substringAfterLast("/") })
        for (pattern in listOf("file:(", "file:a.kt||\$Absent", "\$Team scope")) {
            share(pattern)
            assertEquals(
                listOf(SkippedInspectionReason.SCOPE_UNDEFINED),
                inspect(paths, scoped).report().gaps.inspections.values.map { it.reason },
            )
        }
        Files.delete(scopes.resolve("Team_scope.xml"))
        loadCommittedScopes(project, root)
        assertEquals(1, inspect(paths, scoped).report().gaps.inspections.values.size)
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
