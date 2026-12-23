package io.github.amichne.kast.coordinator

import io.github.amichne.kast.kernel.Refinement
import java.nio.file.Files
import java.nio.file.Path
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.jupiter.api.Assertions.*
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir

class VersionedServiceLifecycleTest {
    @Test
    fun `restart retains installation epoch while separate installations remain distinct`(@TempDir root: Path) {
        val first = product(root.resolve("a"))
        val second = product(root.resolve("b"))
        val a = (CoordinatorInstallationState.admit(first) as Refinement.Refined).value
        assertEquals(a, (CoordinatorInstallationState.admit(first) as Refinement.Refined).value)
        assertNotEquals(a, (CoordinatorInstallationState.admit(second) as Refinement.Refined).value)
    }

    @Test
    fun `changed payload cannot reuse an old epoch`(@TempDir root: Path) {
        val installation = product(root.resolve("product"))
        assertTrue(CoordinatorInstallationState.admit(installation) is Refinement.Refined)
        val epoch = Files.readString(installation.resolve("state/epoch.json"))
        Files.writeString(installation.resolve("lib/control.jar"), "different payload")
        assertEquals(
            Refinement.Rejected(InstallationStateFailure.EPOCH_REJECTED),
            CoordinatorInstallationState.admit(installation),
        )
        assertEquals(epoch, Files.readString(installation.resolve("state/epoch.json")))
    }

    @Test
    fun `malformed epoch and foreign state never become fresh ownership`(@TempDir root: Path) {
        val installation = product(root.resolve("product"))
        val state = Files.createDirectory(installation.resolve("state"))
        Files.writeString(state.resolve("epoch.json"), "{}")
        assertEquals(
            Refinement.Rejected(InstallationStateFailure.EPOCH_REJECTED),
            CoordinatorInstallationState.admit(installation),
        )
        assertEquals("{}", Files.readString(state.resolve("epoch.json")))
        val other = product(root.resolve("other"))
        Files.createSymbolicLink(other.resolve("state"), state)
        assertEquals(
            Refinement.Rejected(InstallationStateFailure.PATH_REJECTED),
            CoordinatorInstallationState.admit(other),
        )
        assertEquals("{}", Files.readString(state.resolve("epoch.json")))
    }

    @Test
    fun `current distribution above historical inventory ceiling is admitted`(@TempDir root: Path) {
        val installation = product(root.resolve("product"))
        repeat(4_097) { Files.writeString(installation.resolve("share/resource-$it"), "") }
        assertTrue(CoordinatorInstallationState.admit(installation) is Refinement.Refined)
    }

    @Test
    fun `traversal budget applies across all payload trees`(@TempDir root: Path) {
        val installation = product(root.resolve("product"))
        // Each tree fits individually; their combined entries exceed the installed traversal budget.
        for (tree in listOf("bin", "lib", "share")) {
            repeat(11_000) { Files.createDirectory(installation.resolve("$tree/d-$it")) }
        }
        assertEquals(
            Refinement.Rejected(InstallationStateFailure.PAYLOAD_LIMIT_EXCEEDED),
            CoordinatorInstallationState.admit(installation),
        )
        assertFalse(Files.exists(installation.resolve("state")))
    }

    @Test
    fun `shared admission preserves the historical payload identity bytes`(@TempDir root: Path) {
        val installation = product(root.resolve("product"))
        assertTrue(CoordinatorInstallationState.admit(installation) is Refinement.Refined)
        val expected = java.security.MessageDigest.getInstance("SHA-256")
        expected.update(installation.toString().toByteArray())
        for ((path, content) in listOf("bin/kast" to "launcher", "lib/control.jar" to "payload")) {
            expected.update(0)
            expected.update(path.toByteArray())
            expected.update(0)
            expected.update(content.toByteArray())
        }
        val epoch =
            kotlinx.serialization.json.Json.parseToJsonElement(
                Files.readString(installation.resolve("state/epoch.json"))
            )
        assertEquals(
            "sha256:" + java.util.HexFormat.of().formatHex(expected.digest()),
            epoch.jsonObject.getValue("installation").jsonPrimitive.content,
        )
    }

    private fun product(root: Path): Path {
        listOf("bin", "lib", "share").forEach { Files.createDirectories(root.resolve(it)) }
        Files.writeString(root.resolve("lib/control.jar"), "payload")
        Files.writeString(root.resolve("bin/kast"), "launcher")
        return root.toRealPath()
    }
}
