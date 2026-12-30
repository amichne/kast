package io.github.amichne.kast.runtime.hosted

import com.intellij.codeInspection.ex.InspectionToolRegistrar
import io.github.amichne.kast.protocol.contract.InspectionFileGapReason
import io.github.amichne.kast.protocol.contract.SkippedInspectionReason
import java.nio.file.Path
import kotlinx.coroutines.runBlocking

/** `EmptyMethod` belongs to the Java plugin, which the test IDE has and a Kast installation does not. */
private const val IDE_DEFAULTS =
    """
    <profile version="1.0">
      <option name="myName" value="Defaults" />
      <inspection_tool class="EmptyMethod" enabled="false" level="WARNING" enabled_by_default="false" />
    </profile>
    """

private const val COROUTINES =
    "package kotlinx.coroutines\n\nfun <T> runBlocking(block: suspend () -> T): T = TODO(\"\$block\")\n"

private const val BLOCKING =
    "package app\n\nimport kotlinx.coroutines.runBlocking\n\nfun load(): Int = runBlocking { 1 }\n"

private const val SUSPENDING = "package app\n\nsuspend fun show(): Int = load()\n"

/** The IDE runs these inspections on a project or in an editor, and Kast runs them on the selected files. */
class NativeProjectInspectionTest : NativeInspectionFixtureTest() {
    fun testTheDefaultsOfTheIdeGiveACompleteAnswer() = runBlocking {
        val path = source("package app\n\n/** Adds one to [value]. */\nfun next(value: Int): Int = value + 1\n")
        val report = inspect(listOf(path), IDE_DEFAULTS).report()
        assertTrue(report.gaps.toString(), report.gaps.isEmpty())
        assertEquals(
            listOf("UnnecessaryModuleDependencyInspection"),
            report.inspectionsOutsideFiles.values.map { it.value },
        )
    }

    /** A new inspection of the platform must get its own entry before a profile can enable it without a gap. */
    fun testNoInspectionOfTheIdeNeedsAnUnknownRun() = runBlocking {
        val _ = source("package app\n")
        val every =
            InspectionToolRegistrar.getInstance().createTools().joinToString("\n") {
                """<inspection_tool class="${it.shortName}" enabled="true" level="ERROR" enabled_by_default="true" />"""
            }
        val profile = profileOf().replace("</profile>", "$every</profile>")
        val skipped = inspect(emptyList(), profile).report().gaps.inspections.values
        assertEquals(
            listOf("EmptyMethod"),
            skipped.filter { it.reason != SkippedInspectionReason.EDITOR_ONLY }.map { it.rule.value },
        )
    }

    fun testALinkThatHasNoTargetIsAFinding() = runBlocking {
        val text = "package app\n\n/** See [Missing]. */\nfun next(): Int = 1\n"
        val suppressed = text.replace("fun next", "@Suppress(\"KDocUnresolvedReference\")\nfun next")
        val (open, silent) = sources(mapOf("app/A.kt" to text, "app/B.kt" to suppressed.replace("next", "other")))
        assertEquals(listOf("KDocUnresolvedReference:3"), findings(open, "KDocUnresolvedReference"))
        assertEquals(emptyList<String>(), findings(silent, "KDocUnresolvedReference", "RedundantSuppression"))
    }

    fun testASyntaxErrorIsAFinding() = runBlocking {
        val report = inspect(listOf(source("package app\n\nfun next(: Int = 1\n")), profileOf("Annotator")).report()
        assertTrue(report.rules().toString(), "Annotator" in report.rules())
        assertEquals(listOf(InspectionFileGapReason.COMPILER_ERRORS), report.gaps.files.values.map { it.reason })
    }

    fun testOnlyASuppressionWithoutAnEffectIsRedundant() = runBlocking {
        val needed = "package app\n\n@Suppress(\"RedundantUnitReturnType\")\nfun next(): Unit {\n    println()\n}\n"
        val redundant = needed.replace("next(): Unit", "other()")
        val (kept, path) = sources(mapOf("app/A.kt" to needed, "app/B.kt" to redundant))
        assertEquals(emptyList<String>(), findings(kept, "RedundantSuppression"))
        assertEquals(listOf("RedundantSuppression:3"), findings(path, "RedundantSuppression"))
    }

    /** The caller is outside the selection, so the finding needs the whole project. */
    fun testABlockingCallBelowASuspendFunctionIsAFinding() = runBlocking {
        val paths =
            sources(
                mapOf(
                    "app/Blocking.kt" to BLOCKING,
                    "app/Suspending.kt" to SUSPENDING,
                    "coroutines/Coroutines.kt" to COROUTINES,
                    "app/Suppressed.kt" to
                        BLOCKING.replace("fun load", "@Suppress(\"RunBlocking\")\nfun suppressed") +
                            "\nsuspend fun other(): Int = suppressed()\n",
                )
            )
        val profile = profileOf("RunBlocking", "RedundantSuppression")
        val report = inspect(listOf(paths.first(), paths.last()), profile).report()
        assertTrue(report.gaps.toString(), report.gaps.isEmpty())
        assertEquals(listOf("RunBlocking"), report.rules())
        with(report.findings.values.single().problem) {
            assertEquals(paths[0].toString(), site.file.value)
            assertEquals(
                "RunBlocking builder called from coroutine\napp.show at Suspending.kt:3\n" +
                    "app.load at Suspending.kt:3\n--> runBlocking at Blocking.kt:5",
                message.value,
            )
        }
        assertEquals(emptyList<String>(), inspect(listOf(paths[1]), profile).report().rules())
    }

    private suspend fun findings(path: Path, vararg rules: String): List<String> {
        val report = inspect(listOf(path), profileOf(*rules)).report()
        assertTrue(report.gaps.toString(), report.gaps.isEmpty())
        return report.findings.values.map { "${it.problem.rule.value}:${it.problem.site.line}" }
    }
}
