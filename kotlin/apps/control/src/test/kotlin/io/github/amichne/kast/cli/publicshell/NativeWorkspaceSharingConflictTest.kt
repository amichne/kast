package io.github.amichne.kast.cli.publicshell

import java.nio.file.Files
import java.nio.file.Path
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Tag
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir

@Tag("public-launcher")
class NativeWorkspaceSharingConflictTest {
    @Test
    fun `the CLI preserves the explicit conflict without launching the Host`(@TempDir evidence: Path) {
        NativePublicFixture(evidence).use { fixture ->
            val saved = fixture.installation.resolve("config/environment")
            val key = "KAST_WORKSPACE_DEPENDENCY_SHARING"
            Files.writeString(saved, "$key=SHARED\n")
            NativeManagedWorkspaceFixture(fixture)
            Files.writeString(saved, "$key=PRIVATE\n")
            fixture.startSemanticCoordinator()
            val query = listOf("query", "--workspace", fixture.workspace.toString(), "--name", "OrderService", "--json")
            fixture.assertExit(fixture.start("conflict", query), 4, "conflict")
            val cli =
                Json.parseToJsonElement(Files.readString(evidence.resolve("conflict.stdout")))
                    .jsonObject
                    .getValue("document")
                    .jsonObject
            assertEquals("CONFIGURATION_CONFLICT", cli.getValue("failure").jsonPrimitive.content)
            val conflict = cli.getValue("conflict").jsonObject
            assertEquals("SHARED", conflict.getValue("recorded").jsonPrimitive.content)
            assertEquals("PRIVATE", conflict.getValue("requested").jsonPrimitive.content)
            assertEquals("SAVED_INSTALLATION", conflict.getValue("source").jsonPrimitive.content)
            assertEquals(saved.toString(), conflict.getValue("location").jsonPrimitive.content)
            assertTrue(cli.getValue("recovery").jsonPrimitive.content.contains(key))
        }
    }
}
