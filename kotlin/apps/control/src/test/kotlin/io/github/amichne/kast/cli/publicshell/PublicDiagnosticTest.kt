package io.github.amichne.kast.cli.publicshell

import io.github.amichne.kast.coordinator.query.PublicToolCanonical
import io.github.amichne.kast.coordinator.query.PublicToolContract
import io.github.amichne.kast.kernel.Refinement
import io.github.amichne.kast.protocol.registry.PublicToolIdentity
import kotlinx.serialization.json.jsonPrimitive
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertInstanceOf
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class PublicDiagnosticTest {
    @Test
    fun `diagnostic check admits the existing diagnostic tool without query wrapping`() {
        val parsed =
            parsePublicCliArguments(
                listOf("diagnostic", "check", "--path", "src/main/kotlin", "--max-diagnostics", "7")
            )
        assertTrue(parsed is Refinement.Refined, parsed.toString())
        val command = (parsed as Refinement.Refined).value as PublicCliCommand.Query
        val input = (command.input as PublicCliInput.Lowered).arguments
        assertEquals("src/main/kotlin", input.getValue("relative_path").jsonPrimitive.content)
        assertEquals("7", input.getValue("max_diagnostics").jsonPrimitive.content)
        val admitted = PublicToolContract.admit(PublicToolIdentity.CHECK_DIAGNOSTICS, input)
        assertTrue(admitted is Refinement.Refined, admitted.toString())
        assertTrue((admitted as Refinement.Refined).value.canonical is PublicToolCanonical.Diagnostics)
    }

    @Test
    fun `diagnostic check passes each issued continuation to the canonical request`() {
        for (family in listOf("diagnostic:v1", "diagnostic-output:v1")) {
            val token = "$family:19acdfad-1058-419e-881a-e57e2bf36d88"
            val parsed = parsePublicCliArguments(listOf("diagnostic", "check", "--path", ".", "--continuation", token))
            assertTrue(parsed is Refinement.Refined, parsed.toString())
            val command = (parsed as Refinement.Refined).value as PublicCliCommand.Query
            val input = (command.input as PublicCliInput.Lowered).arguments
            val admitted = PublicToolContract.admit(PublicToolIdentity.CHECK_DIAGNOSTICS, input)
            assertTrue(admitted is Refinement.Refined, admitted.toString())
            val canonical =
                assertInstanceOf(
                    PublicToolCanonical.Diagnostics::class.java,
                    (admitted as Refinement.Refined).value.canonical,
                )
            assertEquals(token, canonical.request.continuation?.value)
        }
    }

    @Test
    fun `diagnostics require explicit scope and reject query options`() {
        for (arguments in
            listOf(
                listOf("diagnostic", "check"),
                listOf("diagnostic", "check", "--path", ".", "--name", "A"),
                listOf("diagnostic", "check", "--path", ".", "--max-diagnostics", "seven"),
            )) assertTrue(parsePublicCliArguments(arguments) is Refinement.Rejected, arguments.toString())
    }
}
