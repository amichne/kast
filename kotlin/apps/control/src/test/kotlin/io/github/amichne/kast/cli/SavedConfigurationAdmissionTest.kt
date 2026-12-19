package io.github.amichne.kast.cli

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class SavedConfigurationAdmissionTest {
    @Test
    fun `private installer refuses former semantic and configuration commands`() {
        for (arguments in
            listOf(
                listOf("tool", "search_classes"),
                listOf("symbol", "discover"),
                listOf("config", "show"),
                listOf("codex"),
            )) {
            val exit = privateInstallerCommand(arguments)
            assertEquals(2, exit.code)
            assertTrue(exit is CliExit.BoundaryRejected)
            assertTrue(
                (exit as CliExit.BoundaryRejected).document.value.contains("UNSUPPORTED_PRIVATE_INSTALLER_COMMAND")
            )
        }
    }
}
