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
            val _ = NativeManagedWorkspaceFixture(fixture)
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

    @Test
    fun `the CLI names the recorded Gradle home without launching the Host`(@TempDir evidence: Path) {
        NativePublicFixture(evidence).use { fixture ->
            val saved = fixture.installation.resolve("config/environment")
            val recorded = NativeManagedWorkspaceFixture(fixture).deployment.gradleHome
            val other = Files.createDirectory(evidence.toRealPath().resolve("other-gradle"))
            Files.writeString(saved, "GRADLE_USER_HOME=$other\n")
            fixture.startSemanticCoordinator()
            val query = listOf("query", "--workspace", fixture.workspace.toString(), "--name", "OrderService", "--json")
            fixture.assertExit(fixture.start("gradle-home", query), 4, "gradle-home")
            val cli =
                Json.parseToJsonElement(Files.readString(evidence.resolve("gradle-home.stdout")))
                    .jsonObject
                    .getValue("document")
                    .jsonObject
            assertEquals("CONFIGURATION_CONFLICT", cli.getValue("failure").jsonPrimitive.content)
            val conflict = cli.getValue("conflict").jsonObject.mapValues { it.value.jsonPrimitive.content }
            assertEquals("GRADLE_HOME", conflict.getValue("type"))
            assertEquals(recorded.toString(), conflict.getValue("recorded"))
            assertEquals(other.toString(), conflict.getValue("requested"))
            assertEquals(saved.toString(), conflict.getValue("location"))
            assertTrue(cli.getValue("recovery").jsonPrimitive.content.contains(recorded.toString()))
        }
    }
}
