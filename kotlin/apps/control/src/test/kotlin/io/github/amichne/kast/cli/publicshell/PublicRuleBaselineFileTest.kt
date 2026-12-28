package io.github.amichne.kast.cli.publicshell

import io.github.amichne.kast.kernel.Refinement
import java.io.InputStream
import java.nio.file.Files
import java.nio.file.Path
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir

/** Which files and arguments the baseline commands admit, before Kast opens a session. */
class PublicRuleBaselineFileTest {
    private val diagnostics = StringBuilder()

    @Test
    fun `a file that is not a baseline of the rule names its problem and opens no session`(@TempDir directory: Path) {
        val key = "v1:function:app.once:()"
        val cases =
            listOf(
                RuleFixtures.text("rule-file", "list") to "MALFORMED_RULE_BASELINE",
                RuleFixtures.rule to "MALFORMED_RULE_BASELINE",
                RuleFixtures.baseline.replace("\"calls\": 1", "\"calls\": 1, \"line\": 3") to "MALFORMED_RULE_BASELINE",
                RuleFixtures.baseline.replace("\"format\": 1", "\"format\": 2, \"waivers\": []") to
                    "UNSUPPORTED_RULE_BASELINE_FORMAT",
                RuleFixtures.baseline.replace("\"no-direct-save\"", "\"no-direct-refund\"") to
                    "RULE_BASELINE_FOR_OTHER_RULE",
                RuleFixtures.baseline.replace("shop.save:(kotlin.String)", "shop.save:(kotlin.Int)") to
                    "RULE_BASELINE_FOR_OTHER_TARGET",
                RuleFixtures.baseline.replace(key, "exact:v5:T") to "INVALID_DECLARATION_KEY (UNSUPPORTED_VERSION)",
                RuleFixtures.baseline.replace("\"calls\": 1", "\"calls\": 0") to "INVALID_CALL_COUNT",
                RuleFixtures.baseline.replace("app.twice", "app.once") to "REPEATED_DECLARATION_KEY",
            )
        Files.writeString(directory.resolve("rule.json"), RuleFixtures.rule)
        for ((content, expected) in cases) {
            Files.writeString(directory.resolve("baseline.json"), content)
            assertEquals(PublicShellExit.INPUT, reject(directory, "baseline.json").exit, expected)
            assertTrue(expected in diagnostics, "$expected: $diagnostics")
        }
        assertEquals(PublicShellExit.IO, reject(directory, "absent.json").exit)
        assertTrue("RULE_BASELINE_UNREADABLE" in diagnostics, diagnostics.toString())
    }

    @Test
    fun `the commands take one rule file, and only the check takes a baseline`() {
        assertEquals(
            Refinement.Refined(
                PublicCliCommand.RuleCheck(PublicCliWorkspace.Current, "r.json", PublicCliBaseline.File("b.json"))
            ),
            parsePublicCliArguments(listOf("rule", "check", "r.json", "--baseline", "b.json")),
        )
        assertEquals(
            Refinement.Refined(PublicCliCommand.RuleBaseline(PublicCliWorkspace.Selected("shop"), "r.json")),
            parsePublicCliArguments(listOf("rule", "baseline", "r.json", "--workspace", "shop")),
        )
        assertEquals(
            Refinement.Rejected(PublicCliInvocationFailure.RULE_FILE_REQUIRED),
            parsePublicCliArguments(listOf("rule", "baseline")),
        )
        for (words in
            listOf(
                listOf("rule", "baseline", "r.json", "--baseline", "b.json"),
                listOf("rule", "check", "r.json", "--baseline", ""),
            )) assertTrue(parsePublicCliArguments(words) is Refinement.Rejected, words.toString())
    }

    private fun reject(directory: Path, baseline: String): PublicPreparedOutput {
        diagnostics.clear()
        return preparePublicCli(
            argv = listOf("rule", "check", "rule.json", "--baseline", baseline),
            input = InputStream.nullInputStream(),
            directory = directory,
            session = { _ -> error("A rejected baseline opened a session") },
            diagnostic = { diagnostics.append(it) },
        )
    }
}
