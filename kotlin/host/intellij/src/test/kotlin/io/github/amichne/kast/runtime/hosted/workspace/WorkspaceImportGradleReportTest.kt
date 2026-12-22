package io.github.amichne.kast.runtime.hosted.workspace

import io.github.amichne.kast.protocol.contract.GradleImportFailureCause
import io.github.amichne.kast.protocol.contract.GradleImportFailureLocation
import io.github.amichne.kast.protocol.contract.GradleImportRejection
import java.nio.file.Path
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test

class WorkspaceImportGradleReportTest {
    private val root = Path.of("/workspace/sample")
    private val scriptFailure =
        """
        e: file://$root/build.gradle.kts:2:12: Initializer type mismatch: expected 'Int', actual 'String'.

        FAILURE: Build failed with an exception.

        * Where:
        Build file '$root/build.gradle.kts' line: 2

        * What went wrong:
        Script compilation error:

          Line 2: val x: Int = "no"
                             ^ Initializer type mismatch: expected 'Int', actual 'String'.

        1 error

        * Try:
        > Run with --stacktrace option to get the stack trace.
        """
            .trimIndent() + "\n"
    private val message =
        "Script compilation error: Line 2: val x: Int = \"no\" " +
            "^ Initializer type mismatch: expected 'Int', actual 'String'. 1 error"

    @Test
    fun `a build script that does not compile explains an import without an exception`() {
        val printed = report(scriptFailure).failure()
        assertEquals(
            GradleImportRejection(
                GradleImportFailureCause.BUILD_FAILED,
                "/state/log/idea.log",
                GradleImportFailureLocation("build.gradle.kts", 2),
                message,
            ),
            importFailureObservation(null, root, WorkspaceImportSyncErrors(), printed)
                .rejection(Path.of("/state/log/idea.log")),
        )
    }

    @Test
    fun `fragments of a line read the same as the whole text`() {
        val fragments = WorkspaceImportGradleReport()
        scriptFailure.chunked(7).forEach(fragments::append)
        assertEquals(report(scriptFailure).failure(), fragments.failure())
    }

    @Test
    fun `only the first of two failures is kept`() {
        val second = "* Where:\nBuild file '/other.kts' line: 9\n* What went wrong:\nsecond\n* Try:\n"
        assertEquals(report(scriptFailure).failure(), report(scriptFailure + second).failure())
    }

    @Test
    fun `a failure without a build file has no site and no URL credentials`() {
        assertEquals(
            GradlePrintedFailure(null, "Could not GET https://repo.example/a.pom"),
            report("* What went wrong:\nCould not GET https://user:token@repo.example/a.pom\n").failure(),
        )
    }

    @Test
    fun `output without a failure explains nothing`() {
        assertEquals(null, report("warning: deprecated\n* Try:\n> Run with --info\n").failure())
    }

    @Test
    fun `an exception takes priority over the printed failure`() {
        val observation =
            importFailureObservation(
                IllegalStateException("daemon"),
                root,
                WorkspaceImportSyncErrors(),
                report(scriptFailure).failure(),
            )
        assertEquals(GradleImportFailureCause.IMPORT_EXCEPTION, observation.cause)
        assertEquals("java.lang.IllegalStateException: daemon", observation.rootFailure)
    }

    private fun report(text: String) = WorkspaceImportGradleReport().apply { append(text) }
}
