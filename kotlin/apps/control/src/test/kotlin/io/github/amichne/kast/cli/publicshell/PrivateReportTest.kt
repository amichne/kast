package io.github.amichne.kast.cli.publicshell

import io.github.amichne.kast.kernel.Refinement
import java.io.InputStream
import java.nio.file.Path
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

/** `kast workspace wait` is the only command that works and that the command list omits. */
class PrivateReportTest {
    private val rejected = Refinement.Rejected(PublicCliInvocationFailure.INVALID_COMMAND)

    @Test
    fun `the query command has no report form`() {
        for (report in PrivateReport.entries) {
            assertEquals(rejected, parsePublicCliArguments(listOf("query", report.word)), report.word)
            assertEquals(rejected, parsePublicCliArguments(listOf("query", report.word, "--ref", "exact:v5:A")))
            assertEquals(
                Refinement.Rejected(PublicCliInvocationFailure.INVALID_DESCRIBE_COMMAND),
                parsePublicCliArguments(listOf("describe", "query.${report.word}")),
            )
        }
    }

    @Test
    fun `a report has no help, and discovery and the installed help catalog do not name it`() {
        for (report in PrivateReport.entries) {
            assertEquals(
                PublicCliFlag.HELP.irrelevant(),
                parsePublicCliArguments(listOf(PrivateReport.NAMESPACE, report.word, "--help")),
            )
        }
        for (words in listOf(listOf("report"), listOf("report", "--help"), listOf("report", "sites", "extra"))) {
            assertEquals(rejected, parsePublicCliArguments(words), "$words")
        }
        assertTrue(PublicCliCommandId.entries.none { it.argv.first() == PrivateReport.NAMESPACE })
        assertFalse("kast ${PrivateReport.NAMESPACE}" in publicCliHelp(null))
        assertTrue(
            PublicFrontendCatalog.document(listOf("lib/kast-cli.jar")).help.none {
                it.arguments.first() == PrivateReport.NAMESPACE
            }
        )
    }

    @Test
    fun `workspace help names only the wait command`() {
        for (argv in listOf(listOf("workspace", "--help"), listOf("workspace", "wait", "--help"))) {
            val help = preparePublicCli(argv, InputStream.nullInputStream(), Path.of("/"))
            assertEquals(PublicShellExit.COMPLETE, help.exit)
            assertTrue(help.text.startsWith("kast workspace wait "), help.text)
            assertFalse("session-start" in help.text, help.text)
        }
        val hook = preparePublicCli(listOf("hook", "--help"), InputStream.nullInputStream(), Path.of("/"))
        assertEquals(PublicShellExit.INPUT, hook.exit)
    }
}
