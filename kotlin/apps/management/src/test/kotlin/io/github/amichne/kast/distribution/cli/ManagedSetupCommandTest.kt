package io.github.amichne.kast.distribution.cli

import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class ManagedSetupCommandTest {
    @Test
    fun `public setup admits skill export and version listing`() {
        for (arguments in
            listOf(
                listOf("install", "skill", "--output", "custom skills", "--json"),
                listOf("versions", "--json"),
            )) assertTrue(parseManagementCommand(arguments) is ManagementParsing.Selected, arguments.toString())
    }

    @Test
    fun `retired setup rejects before an effect is selected`() {
        for (arguments in
            listOf(
                listOf("connect", "codex"),
                listOf("plugin", "codex"),
                listOf("install", "skill", "--force"),
                listOf("install", "skill", "--mcp"),
                // An agent installs the Kast plugin with its own commands, not through a Kast harness install.
                listOf("install", "codex"),
                listOf("install", "copilot"),
                listOf("install", "pi"),
            )) assertTrue((parseManagementCommand(arguments) as ManagementParsing.Print).error, arguments.toString())
    }
}
