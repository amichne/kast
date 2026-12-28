package io.github.amichne.kast.cli.publicshell

import io.github.amichne.kast.kernel.Refinement
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

/** A usage error names its problem, the flag that has it and the values that the flag accepts. */
class PublicCliArgumentDiagnosticTest {
    @Test
    fun `each problem of each flag names the flag`() {
        for (flag in PublicCliFlag.entries) for (problem in PublicCliFlagProblem.entries) {
            val diagnostic = publicCliArgumentDiagnostic(PublicCliArgumentFailure.Flag(flag, problem))
            assertTrue(diagnostic.startsWith("kast: ${problem.name}. "), diagnostic)
            assertTrue(flag.spelling in diagnostic, diagnostic)
        }
    }

    @Test
    fun `a refused value, the help of a command and discovery list the same accepted values`() {
        for (command in PublicCliCommandId.entries) {
            val help = publicCliHelp(command)
            for (flag in flagsFor(command)) {
                assertTrue(flag.optionalUsage() in help, "${command.id} ${flag.spelling}")
                val refused = flag.invalidValue().failure
                for (value in flag.values().spellings) {
                    assertTrue(value in publicCliArgumentDiagnostic(refused), "${flag.spelling} $value")
                    assertTrue(value in flag.usage(), "${flag.spelling} $value")
                }
            }
        }
    }

    @Test
    fun `a flag takes a value exactly when its values are not empty`() {
        for (flag in PublicCliFlag.entries) assertEquals(
            flag.takesValue || flag.inlineValue != null,
            flag.values() != PublicCliFlagValues.None,
            flag.spelling,
        )
    }

    @Test
    fun `each listed value is accepted and any other value names its flag`() {
        val commands =
            mapOf(
                PublicCliFlag.FORMAT to listOf("rule", "check", "r.json"),
                PublicCliFlag.KIND to listOf("query", "--all"),
                PublicCliFlag.NAME_MATCH to listOf("query", "--name", "A"),
                PublicCliFlag.RELATION to listOf("query", "--name", "A"),
                PublicCliFlag.THEN to listOf("query", "--name", "A"),
                PublicCliFlag.OUTPUT to listOf("query", "--name", "A"),
                PublicCliFlag.FIELDS to listOf("query", "--name", "A"),
                PublicCliFlag.VISIBILITY to listOf("query", "--name", "A"),
                PublicCliFlag.MODIFIER to listOf("query", "--name", "A"),
                PublicCliFlag.MODALITY to listOf("query", "--name", "A"),
                PublicCliFlag.NONE to listOf("query", "--name", "A"),
                PublicCliFlag.ACCEPTED_COMPLETENESS to listOf("query", "--name", "A"),
                PublicCliFlag.RELATION_SOURCES to listOf("query", "--name", "A", "--relation", "callers"),
                PublicCliFlag.RELATION_GENERATED to listOf("query", "--name", "A", "--relation", "callers"),
                PublicCliFlag.FLOW to listOf("report", "impact", "--ref", "exact:v5:A"),
                PublicCliFlag.REGION to listOf("source", "read", "--ref", "exact:v5:A"),
                PublicCliFlag.TEXT to listOf("source", "read", "--ref", "exact:v5:A"),
                PublicCliFlag.SECTION to listOf("describe", "query"),
            )
        assertEquals(PublicCliFlag.entries.filter { it.values().spellings.isNotEmpty() }.toSet(), commands.keys)
        for ((flag, command) in commands) {
            for (value in flag.values().spellings) {
                val parsed = parsePublicCliArguments(command + listOf(flag.spelling, value))
                assertTrue(parsed is Refinement.Refined, "${flag.spelling} $value: $parsed")
            }
            assertEquals(flag.invalidValue(), parsePublicCliArguments(command + listOf(flag.spelling, "other")))
        }
    }

    @Test
    fun `an unknown flag is named without its value`() {
        assertEquals(
            "kast: UNKNOWN_OPTION. No kast command has the flag --max-sites. " +
                "Add --help to the command to list its flags.",
            diagnostic("query", "--max-sites=/home/person/secret"),
        )
        assertFalse("secret" in diagnostic("query", "--/home/person/secret"))
    }

    @Test
    fun `a flag that needs another flag names it`() {
        val cases =
            mapOf(
                listOf("--name", "A", "--flow", "kotlin-forward-v1") to "--flow" to "--impact-seed",
                listOf("--ref", "exact:v5:A", "--kind", "class") to "--kind" to "--all",
                listOf("--key", "v1:class:demo.Order", "--kind", "class") to "--kind" to "--source-set",
                listOf("--all", "--locals") to "--locals" to "--name",
                listOf("--all", "--library", "a.b") to "--library" to "--name",
                listOf("--name", "A", "--relation-in", "src") to "--relation-in" to "--relation ",
                listOf("--name", "A", "--then=trace", "--output", "occurrences") to "--output" to "--output symbols",
                listOf("--name", "A", "--output", "occurrences", "--fields", "name") to
                    "--fields" to
                    "--output symbols",
            )
        for ((case, companion) in cases) {
            val (flags, flag) = case
            val diagnostic = diagnostic("query", *flags.toTypedArray())
            assertTrue(diagnostic.startsWith("kast: CONFLICTING_OPTION. $flag does not apply"), diagnostic)
            assertTrue(companion in diagnostic, diagnostic)
        }
    }

    @Test
    fun `an unknown command lists the commands`() {
        for (command in PublicCliCommandId.entries) {
            assertTrue("kast ${command.argv.joinToString(" ")}" in diagnostic("query", "other"), command.id)
            assertTrue(command.id in diagnostic("describe", "other"), command.id)
        }
        for (command in PublicAgentCommand.entries) assertTrue(command.id in diagnostic("describe", "other"))
    }

    @Test
    fun `the help of an edit command shows that command`() {
        for (command in PublicCliCommandId.entries.filter { it.edits }) {
            val example = publicCliHelp(command).lines().single { it.startsWith("Example: ") }
            assertTrue("kast ${command.argv.joinToString(" ")} " in example, example)
        }
    }

    private fun diagnostic(vararg argv: String): String =
        publicCliArgumentDiagnostic((parsePublicCliArguments(argv.toList()) as Refinement.Rejected).failure)
}
