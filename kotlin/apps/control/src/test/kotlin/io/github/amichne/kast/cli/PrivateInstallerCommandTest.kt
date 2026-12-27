package io.github.amichne.kast.cli

import io.github.amichne.kast.distribution.version.MANAGEMENT_VERSION
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertInstanceOf
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class PrivateInstallerCommandTest {
    @Test
    fun `version names this Control build without an installation`() {
        val exit = assertInstanceOf(InstallerExit.Version::class.java, privateInstallerCommand(listOf("--version")))
        assertEquals(0, exit.code)
        assertEquals("kast $MANAGEMENT_VERSION (IntelliJ plugin)", exit.text)
    }

    @Test
    fun `a malformed build version is a bootstrap rejection`() {
        val exit = rejected(privateInstallerCommand(listOf("--version"), version = " "))
        assertEquals(CliBoundaryExitStatus.BOOTSTRAP, exit.status)
        assertTrue(exit.document.value.contains("PRODUCT_VERSION_INVALID"))
    }

    @Test
    fun `every other command is refused`() {
        for (arguments in
            listOf(
                emptyList(),
                listOf("--help"),
                listOf("--schema"),
                listOf("--version", "--version"),
                listOf("ide", "status"),
                listOf("product", "inspect"),
                listOf("tool", "query_symbols"),
                listOf("change", "plan"),
                listOf("config", "show"),
            )) {
            val exit = rejected(privateInstallerCommand(arguments))
            assertEquals(CliBoundaryExitStatus.USAGE, exit.status, arguments.toString())
            assertTrue(exit.document.value.contains("UNSUPPORTED_PRIVATE_INSTALLER_COMMAND"), arguments.toString())
        }
    }

    private fun rejected(exit: InstallerExit): CliExit.BoundaryRejected =
        assertInstanceOf(InstallerExit.Rejected::class.java, exit).exit
}
